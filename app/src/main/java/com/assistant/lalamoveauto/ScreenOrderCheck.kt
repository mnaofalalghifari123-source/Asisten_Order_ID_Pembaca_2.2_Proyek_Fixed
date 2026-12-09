package com.assistant.lalamoveauto

/** Immutable snapshot. Paths use original Android child indices, including skipped siblings. */
internal class VisibleBlock(
    val fields: List<Field> = emptyList(),
    val children: List<VisibleBlock> = emptyList(),
    val viewId: String = "",
    val list: Boolean = false,
    val item: Boolean = false,
    val interactive: Boolean = false,
    val top: Int = 0,
    val path: List<Int> = emptyList(),
    val bounds: Box = Box(0, 0, 0, 0),
    val enabled: Boolean = true
) {
    fun walk(): Sequence<VisibleBlock> = sequence {
        yield(this@VisibleBlock)
        children.forEach { yieldAll(it.walk()) }
    }

    fun allFields() = walk().flatMap { it.fields.asSequence() }.toList()
}

internal enum class ReadingVerdict(val label: String) {
    MATCH("cocok"), NO_FARE("tarif belum terbaca"), FARE("tarif di bawah minimum"),
    FLEET("armada berbeda"), NO_FLEET("armada belum terbaca"), SCHEDULED("terjadwal"), TYPE("jenis layanan berbeda"),
    DISTANCE("melewati batas jarak"), DESTINATION("tujuan berbeda"),
    NO_TIME("waktu belum terbaca"), NO_TYPE("badge belum terbaca"),
    NO_DISTANCE("jarak jemput belum terbaca"), NO_DESTINATION("tujuan belum terbaca"),
    NO_KEYWORDS("isi kata kunci tujuan dahulu"), AMBIGUOUS("batas kartu tidak jelas")
}

internal data class OrderReading(val detail: Boolean, val items: List<ReadingVerdict>) {
    fun message(): String {
        if (items.isEmpty()) return "Belum menemukan kartu yang dapat dibaca. Periksa secara manual."
        if (detail) return "Detail · " + items.single().label
        if (items.size == 1) return "Kartu terbaca · " + items.single().label
        val numbers = items.mapIndexedNotNull { i, verdict -> if (verdict == ReadingVerdict.MATCH) i + 1 else null }
        val top = if (numbers.isEmpty()) "0 cocok" else "Cocok pada urutan " + numbers.take(6).joinToString(", ")
        return "$top · " + items.size + " kartu terbaca (dari atas)"
    }
}

internal object ScreenOrderCheck {
    private val cardName = Regex("""(?i)(?:(?:order|offer|job)_(?:card|item)|(?:card|item)_(?:order|offer|job))(?:_(?:root|container|layout))?""")
    private val destinationGroup = Regex("""(?i)(?:layout_|row_)?(?:drop_?off|destination|end_address|alamat_tujuan)(?:_(?:address|row|layout|container))?""")
    private val detailTitles = setOf("detail order", "detail pesanan", "rincian pesanan", "rincian order", "detail pengiriman", "order details", "mulai sekarang")

    fun read(root: VisibleBlock, options: Options): OrderReading {
        val screen = inspect(root, options)
        return if (screen.detail) OrderReading(true, listOf(evaluate(root, options)))
        else OrderReading(false, screen.cards.map { it.verdict })
    }

    fun inspect(root: VisibleBlock, options: Options): OrderScreen {
        val rows = mutableListOf<VisibleBlock>()
        fun collect(block: VisibleBlock): Boolean {
            val fields = block.allFields()
            val hasOrderText = fields.any { OrderRules.immediate(it.value) } || OrderRules.hasSchedule(fields)
            if (!hasOrderText) return false
            if (block.item || cardName.matches(block.viewId)) {
                rows.add(block)
                return true
            }
            if (block.list) {
                for (child in block.children) {
                    // Keep a whole list item together, including schedule text outside its clickable header.
                    if (child.walk().any { it.list || it.item || cardName.matches(it.viewId) }) {
                        collect(child)
                    } else {
                        val data = child.allFields()
                        if (OrderRules.kind(data) != null || data.any { OrderRules.immediate(it.value) }) rows.add(child)
                    }
                }
                return true
            }
            // Traverse all siblings; each result is evaluated with its own fields.
            var found = false
            for (child in block.children) if (collect(child)) found = true
            if (!found && block !== root && block.interactive && OrderRules.kind(fields) != null) {
                rows.add(block)
                return true
            }
            return found
        }
        val isDetail = root.walk().any { n -> n.fields.any { it.value.lowercase() in detailTitles } }
        collect(root)
        val hasNamedCard = root.walk().any { cardName.matches(it.viewId) }
        val hasListOfOrders = rows.any { row ->
            val isListed = row.item || root.walk().any { group -> group.list && row in group.children }
            isListed && (OrderRules.kind(row.allFields()) != null || OrderRules.fare(row.allFields()) != null)
        }
        val slider = SwipeControl.find(root)
        val detail = !hasNamedCard && !hasListOfOrders &&
            (isDetail || (rows.isEmpty() && slider.present))
        val cards = if (detail) emptyList() else rows.distinct().sortedBy { it.top }.map {
            OrderCard(it, evaluate(it, options), OrderIdentity.from(it))
        }
        return OrderScreen(detail, isDetail, cards, slider)
    }

    private fun destinations(block: VisibleBlock, fields: List<Field>): List<String> {
        val targets = OrderRules.dropoffs(fields).toMutableList()
        for (group in block.walk()) {
            if (destinationGroup.matches(group.viewId)) {
                targets.addAll(group.allFields().map { it.value }.filterNot(OrderRules.destinationTitle::matches))
            }
            if (group.children.size == 2 && group.children[0].fields.any { OrderRules.destinationTitle.matches(it.value) }) {
                targets.addAll(group.children[1].allFields().map { it.value })
            }
        }
        return targets
    }

    // Detail screens may omit badges or switch from pickup distance to full route length.
    // Only contradictory detail evidence vetoes an already-filtered card.
    fun conflicts(block: VisibleBlock, options: Options): Boolean {
        val fields = block.allFields()
        if (OrderRules.hasSchedule(fields)) return true
        val kind = OrderRules.kind(fields)
        if (kind != null && !OrderRules.permitsKind(options, kind)) return true
        val distance = OrderRules.pickup(fields, emptyList())
        if (distance != null && !OrderRules.passesDistance(options, distance)) return true
        val fare = OrderRules.fare(fields)
        if (fare != null && fare < options.minimumFare) return true
        if (options.fleet.isNotBlank()) {
            val fleets = OrderRules.fleets(fields, options.fleet)
            if (fleets.isNotEmpty() && fleets != setOf(OrderRules.normalize(options.fleet).lowercase())) return true
        }
        if (options.directional) {
            val places = destinations(block, fields)
            if (places.isNotEmpty() && !OrderRules.passesDestination(options, places)) return true
        }
        return false
    }

    fun evaluate(block: VisibleBlock, options: Options): ReadingVerdict {
        val fields = block.allFields()
        if (OrderRules.hasSchedule(fields)) return ReadingVerdict.SCHEDULED
        val anchors = block.walk().filter { n ->
            n.fields.any { OrderRules.immediate(it.value) } &&
                n.children.none { it.allFields().any { f -> OrderRules.immediate(f.value) } }
        }.toList()
        if (anchors.isEmpty()) return ReadingVerdict.NO_TIME
        if (anchors.size != 1) return ReadingVerdict.AMBIGUOUS
        val kind = OrderRules.kind(fields) ?: return ReadingVerdict.NO_TYPE
        if (!OrderRules.permitsKind(options, kind)) return ReadingVerdict.TYPE
        if (options.limit != null) {
            val headerRow = block.walk().firstOrNull { anchors.single() in it.children && it.children.size <= 4 }
            val adjacent = headerRow?.children.orEmpty().flatMap { it.fields }.map { it.value }
            val distance = OrderRules.pickup(fields, adjacent) ?: return ReadingVerdict.NO_DISTANCE
            if (!OrderRules.passesDistance(options, distance)) return ReadingVerdict.DISTANCE
        }
        if (options.directional) {
            if (options.destinations.isEmpty()) return ReadingVerdict.NO_KEYWORDS
            val targets = destinations(block, fields)
            if (targets.none { it.isNotBlank() }) return ReadingVerdict.NO_DESTINATION
            if (!OrderRules.passesDestination(options, targets)) return ReadingVerdict.DESTINATION
        }
        if (options.minimumFare > 0) {
            val fare = OrderRules.fare(fields) ?: return ReadingVerdict.NO_FARE
            if (fare < options.minimumFare) return ReadingVerdict.FARE
        }
        if (options.fleet.isNotBlank()) {
            val fleets = OrderRules.fleets(fields, options.fleet)
            if (fleets.isEmpty()) return ReadingVerdict.NO_FLEET
            if (fleets != setOf(OrderRules.normalize(options.fleet).lowercase())) return ReadingVerdict.FLEET
        }
        return ReadingVerdict.MATCH
    }
}
