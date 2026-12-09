package com.assistant.lalamoveauto

enum class OrderMode(val label: String) {
    PRIORITAS_ONLY("Prioritas"), REGULAR_ONLY("Regular"), ALL_TYPES("Semua")
}

data class Options(
    val mode: OrderMode = OrderMode.ALL_TYPES,
    val distanceOn: Boolean = true,
    val distanceKm: Int = 3,
    val directional: Boolean = false,
    val directionKm: Int = 3,
    val destinations: List<String> = emptyList(),
    val minimumFare: Long = 0,
    val fleet: String = ""
) {
    val limit: Float?
        get() = when {
            directional -> directionKm.toFloat()
            distanceOn -> distanceKm.toFloat()
            else -> null
        }
    val label: String
        get() {
            val kind = if (directional) "Searah" else mode.label
            return limit?.let { "$kind · ≤" + it.toInt() + " km" } ?: "$kind · bebas"
        }
}

data class Field(val id: String, val value: String)

object OrderRules {
    private val space = Regex("""\s+""")
    private val km = Regex("""~?\s*(\d+(?:[.,]\d+)?)\s*km\b""", RegexOption.IGNORE_CASE)
    private val distanceOnly = Regex("""\(?\s*~?\s*\d+(?:[.,]\d+)?\s*km\s*\)?""", RegexOption.IGNORE_CASE)
    private val now = Regex(
        """(?:\(?\s*~?\s*\d+(?:[.,]\d+)?\s*km\s*\)?\s*)?ambil sekarang(?:\s*\(?\s*~?\s*\d+(?:[.,]\d+)?\s*km\s*\)?)?""",
        RegexOption.IGNORE_CASE
    )
    private val scheduled = Regex(
        """(?i)\b(?:\d{1,2}:\d{2}|hari ini|besok|lusa|terjadwal|dijadwalkan|ditunda|tertunda|jadwal tertunda|ambil nanti|pesan nanti|pukul\s+\d{1,2}(?:[.,]\d{2})?|\d{1,2}[/\-]\d{1,2}[/\-]\d{2,4})\b"""
    )
    private val weekday = Regex("""(?i)(?:ambil\s+)?(?:senin|selasa|rabu|kamis|jumat|jum'at|sabtu|minggu)(?:\s*[,–-]?\s+\d.*)?""")
    private val pickupId = Regex("""(?:pickup|pick_up|jemput|approach|distance_to_start).*?(?:distance|jarak)|(?:distance|jarak).*?(?:pickup|pick_up|jemput|to_start)""")
    private val destinationId = Regex("""(?:drop_?off|destination|tujuan|end_address|end_location|delivery_address)""")
    private val destinationLabel = Regex("""(?i)^(?:alamat tujuan|tujuan|drop[\s-]?off|lokasi pengantaran|alamat pengantaran)\s*[:\-]\s*(.+)$""")
    val destinationTitle = Regex("""(?i)(?:alamat tujuan|tujuan|drop[\s-]?off|lokasi pengantaran|alamat pengantaran)\s*:?""")

    private val amount = Regex("""(?i)(?:rp\.?|idr)?\s*([0-9]{1,3}(?:\.[0-9]{3})+|[0-9]+)(?:,00|,-)?""")
    private val currency = Regex("""(?i)(?:rp\.?|idr)\s*[0-9].*""")
    private val fareLabel = Regex("""(?i)(?:harga(?: order)?|tarif(?: order)?|ongkos kirim|pendapatan(?: anda)?|total tarif)\s*[:\-]?\s*((?:rp\.?|idr)?\s*\d.*)""")
    private val fareId = Regex("""(?:^|_)(?:fare|price|freight|reward|earnings)(?:_|$)""")
    private val extraFee = Regex("""(?i)bonus|diskon|discount|tip(?:s)?(?:_|$)|toll|parkir|surcharge|promo|additional|extra""")
    private val fleetLabel = Regex("""(?i)(?:jenis\s+)?(?:armada|kendaraan|vehicle(?: type)?|fleet)\s*[:\-]\s*(.+)""")
    private val fleetId = Regex("""(?i)(?:vehicle|armada|truck_type|fleet)""")
    private val knownFleet = Regex("""(?i)(?:motor(?:cycle)?|sepeda motor|sedan|mobil|mobil pribadi|car|mpv|van|pick[ -]?up(?: bak| box)?|blind van|engkel(?: box| bak)?|cdd(?: bak| box)?|fuso(?: bak| box)?)""")

    fun rupiah(value: String): Long? = amount.matchEntire(normalize(value))?.groupValues?.get(1)
        ?.replace(".", "")?.toLongOrNull()

    fun fare(fields: List<Field>): Long? {
        val labeledPrices = mutableSetOf<Long>()
        val otherPrices = mutableSetOf<Long>()
        for ((index, field) in fields.withIndex()) {
            if (extraFee.containsMatchIn(field.id)) continue
            val value = normalize(field.value)
            val labeled = fareLabel.matchEntire(value)?.groupValues?.get(1)
            if (labeled != null || fareId.containsMatchIn(field.id.lowercase())) {
                rupiah(labeled ?: value)?.let(labeledPrices::add)
            } else if (currency.matches(value)) {
                val previous = fields.getOrNull(index - 1)?.value.orEmpty()
                if (!extraFee.containsMatchIn(previous)) rupiah(value)?.let(otherPrices::add)
            }
        }
        return (labeledPrices.ifEmpty { otherPrices }).singleOrNull()
    }

    fun fleets(fields: List<Field>, requested: String): Set<String> = fields.mapNotNull { field ->
        val text = normalize(field.value)
        fleetLabel.matchEntire(text)?.groupValues?.get(1) ?: text.takeIf {
            fleetId.containsMatchIn(field.id) || knownFleet.matches(it) || it.equals(requested, true)
        }
    }.map { normalize(it).lowercase() }.filter { it.isNotEmpty() }.toSet()

    fun normalize(value: String) = space.replace(value.trim(), " ")
    fun immediate(value: String) = now.matches(normalize(value))
    fun hasSchedule(fields: List<Field>) = fields.any { scheduled.containsMatchIn(it.value) || weekday.matches(it.value) }
    fun kind(fields: List<Field>): OrderMode? = when {
        fields.any { it.value.equals("Prioritas", true) } -> OrderMode.PRIORITAS_ONLY
        fields.any { it.value.equals("Regular", true) || it.value.equals("Reguler", true) } -> OrderMode.REGULAR_ONLY
        else -> null
    }

    fun permitsKind(options: Options, kind: OrderMode?): Boolean =
        kind != null && (options.directional || options.mode == OrderMode.ALL_TYPES || options.mode == kind)

    fun pickup(fields: List<Field>, nearbyHeaderValues: List<String>): Float? {
        val evidence = fields.filter { field ->
            immediate(field.value) || pickupId.containsMatchIn(field.id.lowercase()) ||
                field.value.contains("dari lokasimu", true) ||
                field.value.contains("dari lokasi saat ini", true) ||
                field.value.startsWith("Jarak penjemputan", true)
        }.map { it.value } + nearbyHeaderValues.filter(distanceOnly::matches)
        return evidence.flatMap { line -> km.findAll(line).map { it.groupValues[1] }.toList() }
            .mapNotNull { it.replace(',', '.').toFloatOrNull()?.takeIf(Float::isFinite) }
            .distinct().singleOrNull()
    }

    fun passesDistance(options: Options, actual: Float?): Boolean {
        val limit = options.limit ?: return true
        return actual != null && actual >= 0f && actual <= limit
    }

    fun dropoffs(fields: List<Field>): List<String> = fields.mapNotNull { field ->
        destinationLabel.matchEntire(field.value)?.groupValues?.get(1)
            ?: field.value.takeIf {
                destinationId.containsMatchIn(field.id.lowercase()) && !destinationTitle.matches(it)
            }
    }.distinct()

    fun passesDestination(options: Options, dropoffs: List<String>): Boolean =
        !options.directional || options.destinations.any { key ->
            key.isNotBlank() && dropoffs.any { it.contains(key, ignoreCase = true) }
        }
}
