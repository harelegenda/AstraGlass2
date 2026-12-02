package org.imdtv.iptvtv.data.epg

import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.db.EpgChannelEntity
import org.imdtv.iptvtv.data.db.EpgLinkEntity
import org.imdtv.iptvtv.data.catalogue.detectCountry
import org.imdtv.iptvtv.data.catalogue.canonicalCountryCode

/**
 * Spec §5.3: each channel without a link takes the link of a same-name channel (country and technical tags
 * token-normalised) in the same category country. Donors are only channels already linked in [links],
 * so borrowed links never donate. Donor: a manual link first, else the lowest channel id. Returns new automatic links.
 */
fun borrowSiblings(channels: List<ChannelEntity>, countryOf: (ChannelEntity) -> String?, links: List<EpgLinkEntity>): List<EpgLinkEntity> {
    val byChannel = links.associateBy { it.channelId }
    // Both per channel and regex-heavy (46k channels); sequential so the caller's low priority (GuideWork) holds.
    val keyOf = channels.stream().map { it.id to normaliseChannelName(it.name).name.takeIf(String::isNotEmpty) }
        .collect(java.util.stream.Collectors.toList()).toMap()
    // A mixed category ("SPORTS") has no country: fall back to the channel's own country token or prefix.
    val country = channels.stream().map { c ->
        c.id to (normaliseChannelName(c.name).country ?: countryOf(c) ?: detectCountry(c.name))
    }.collect(java.util.stream.Collectors.toList()).toMap()
    val donors = channels.filter { byChannel[it.id]?.isNoGuide == false && keyOf[it.id] != null }
        .groupBy { keyOf[it.id] to country[it.id] }
        .mapValues { (_, cs) -> byChannel.getValue((cs.firstOrNull { byChannel.getValue(it.id).manual } ?: cs.minBy { it.id }).id) }
    return channels.mapNotNull { c ->
        if (c.id in byChannel) return@mapNotNull null
        val key = keyOf[c.id] ?: return@mapNotNull null
        donors[key to country[c.id]]?.let { EpgLinkEntity(c.id, it.sourceId, it.xmltvId, manual = false) }
    }
}

/** Same-name (logo key) channels with a guide, by id: the slow part of [guideDonors] (a key per channel), worked out once per picker. */
fun guideSiblings(target: ChannelEntity, withGuide: List<ChannelEntity>): List<ChannelEntity> {
    val key = normaliseChannelName(target.name).name.takeIf { it.isNotEmpty() } ?: return emptyList()
    return withGuide.filter { it.id != target.id && normaliseChannelName(it.name).name == key }.sortedBy { it.id }
}

/** "Use guide from…" (spec §5.4): same-name channels first (by id), then channels whose name has every word of [query]. */
fun guideDonors(target: ChannelEntity, withGuide: List<ChannelEntity>, query: String, limit: Int = 50,
                siblings: List<ChannelEntity> = guideSiblings(target, withGuide)): List<ChannelEntity> {
    val others = withGuide.filter { it.id != target.id }
    val words = normaliseChannelName(query).name.split(' ').filter(String::isNotBlank)
    val found = if (words.isEmpty()) emptyList() else {
        val exact = matchingChannels(others, words)
        if (exact.isNotEmpty()) exact else matchingChannels(others, channelCoreName(query).split(' ').filter(String::isNotBlank))
    }
    return (siblings + found).distinctBy { it.id }.take(limit)
}

private fun matchingChannels(channels: List<ChannelEntity>, words: List<String>): List<ChannelEntity> =
    if (words.isEmpty()) emptyList() else channels.filter { channel ->
        val name = normaliseChannelName(channel.name).name.split(' ')
        words.all { queryWord -> name.any { it.contains(queryWord) } }
    }.sortedBy { it.name }

/** An XMLTV channel in one of Your EPG sources, offered by "Use guide from…"; [source] is the source's shown name. */
data class SourceChannel(val sourceId: Long, val xmltvId: String, val name: String, val source: String)

/**
 * "Use guide from…" rows from Your EPG sources ([rows] in source priority order, [labels] by source id): with no [query]
 * the channels named like [target] (logo key, as [guideSiblings]), else those with every word of it, by name.
 * One row per (source, xmltv id), under its first matching display name.
 */
fun sourceChannelChoices(target: String, rows: List<EpgChannelEntity>, labels: Map<Long, String>, query: String,
                         limit: Int = 50): List<SourceChannel> {
    val targetName = normaliseChannelName(target).name
    val words = normaliseChannelName(query).name.split(' ').filter(String::isNotBlank)
    val hits = if (words.isEmpty()) {
        if (targetName.isEmpty()) emptyList() else rows.filter { normaliseChannelName(it.displayName).name == targetName }
    } else {
        val exact = matchingSourceRows(rows, words)
        if (exact.isNotEmpty()) exact else matchingSourceRows(rows, channelCoreName(query).split(' ').filter(String::isNotBlank))
    }
    return hits.distinctBy { it.sourceId to it.xmltvId }.take(limit)
        .map { SourceChannel(it.sourceId, it.xmltvId, it.displayName, labels[it.sourceId].orEmpty()) }
}

private fun matchingSourceRows(rows: List<EpgChannelEntity>, words: List<String>): List<EpgChannelEntity> =
    if (words.isEmpty()) emptyList() else rows.filter { row ->
        val name = normaliseChannelName(row.displayName).name.split(' ')
        words.all { queryWord -> name.any { it.contains(queryWord) } }
    }.sortedBy { it.displayName.lowercase() }

/** Sort key for picker candidates: exact selected country first, then the documented country preference. */
fun guideCountrySortKey(country: String?, selectedCountry: String?): Pair<Int, Int> {
    val canonical = country?.let(::canonicalCountryCode)
    val preferred = when (canonical) {
        "DE" -> 0
        "HR" -> 1
        "RS" -> 2
        "BA" -> 3
        else -> 4
    }
    return (if (selectedCountry != null && canonical == selectedCountry) 0 else 1) to preferred
}
