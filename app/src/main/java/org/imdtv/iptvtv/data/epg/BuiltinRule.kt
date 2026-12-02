package org.imdtv.iptvtv.data.epg

/**
 * Built-in name clean-up rules (spec §4.4). Stored in `NameRuleEntity.pattern` by name.
 * Declaration order is the default rule order: quality/encoding tokens are removed wherever
 * they occur, after bracket and +1 cleanup has removed adjacent noise.
 */
enum class BuiltinRule { COUNTRY_PREFIX, BRACKETS, VIP, PLUS_ONE, QUALITY_SUFFIX }
