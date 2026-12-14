package com.volna.music.wave.core

import com.volna.music.domain.model.Track
import com.volna.music.wave.WaveConfig

/** Контекст разметки: откуда трек пришёл (название категории/плейлиста/полки). */
data class TagLabel(val text: String, val source: String)

/**
 * Эвристики тегов без тяжёлых зависимостей: скрипт названия (язык), словари ключевых слов
 * (настроение, «без слов», ремикс/лайв), жанровые категории и плейлисты, подсказка языка по артисту.
 */
object TagHeuristics {

    private fun kw(vararg words: String) = Regex("(?<![\\p{L}\\p{N}])(?:" + words.joinToString("|") + ")", RegexOption.IGNORE_CASE)
    private fun word(vararg words: String) = Regex("(?<![\\p{L}\\p{N}])(?:" + words.joinToString("|") + ")(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)

    // ───── настроение по ключевым словам в названии (ru+en) ─────
    private val moodKeywords: List<Pair<String, Regex>> = listOf(
        Tags.MOOD_SAD to kw("sad", "грустн", "slow", "ballad", "баллад", "tears", "слёз", "слез", "cry", "плач", "lonely", "одинок", "broken", "heartbreak", "разбит", "goodbye", "прощай", "depress", "тоск", "печал", "sorrow"),
        Tags.MOOD_CALM to kw("chill", "lo-?fi", "calm", "спокой", "relax", "расслаб", "acoustic", "акустик", "lullaby", "колыбел", "sleep", "dream", "soft", "gentle", "тих", "nocturne", "serene", "тишин"),
        Tags.MOOD_ENERGETIC to kw("party", "dance", "club", "remix", "bass", "workout", "gym", "тренир", "energy", "энерги", "power", "fire", "rage", "hard", "drive", "rush", "techno", "dnb", "hardstyle", "pump", "танц", "огонь", "adrenaline"),
        Tags.MOOD_HAPPY to kw("happy", "summer", "feel good", "весел", "радост", "sunshine", "лето", "smile", "good vibes", "joy", "holiday", "праздник", "хит", "fun", "улыб", "счасть", "sunny"),
    )

    // ───── «без слов» ─────
    private val instrumentalKeywords: List<Pair<Regex, Float>> = listOf(
        word("instrumental", "karaoke", "караоке", "минус", "no vocals", "без слов", "инструментал\\p{L}*") to 0.9f,
        word("ost", "soundtrack", "саундтрек") to 0.5f,
        word("score") to 0.4f,
        kw("ambient", "амбиент") to 0.5f,
        kw("lo-?fi") to 0.45f,
        word("beats?", "битов?") to 0.4f,
        kw("piano", "пиано", "фортепиан") to 0.4f,
        kw("orchestr", "symphon", "симфон", "sonata", "соната", "concerto", "nocturne", "prelude", "прелюд", "etude", "étude", "этюд", "quartet", "квартет", "waltz", "вальс") to 0.6f,
        kw("music for (?:sleep|study|focus|work)") to 0.6f,
    )

    /** Сезонные хиты: рождество/Новый год/хэллоуин в названии трека или альбома. */
    private val seasonalRe = Regex(
        kw("christmas", "xmas", "x-mas", "рождеств", "новогодн", "новый год", "новым годом", "с новым", "дед мороз", "снегурочк", "halloween", "хэллоуин", "хеллоуин", "navidad", "noche buena", "noël", "weihnacht").pattern + "|" +
            word("santa claus", "santa clause", "santa baby", "here comes santa", "santa tell me", "jingle bells?", "jingle", "silent night", "winter wonderland", "let it snow", "sleigh", "snowman").pattern,
        RegexOption.IGNORE_CASE,
    )

    /** Текст (название/заголовок) сезонный: рождество/Новый год/хэллоуин. */
    fun isSeasonalText(text: String): Boolean = seasonalRe.containsMatchIn(text)

    private val remixRe = kw("remix", "mix\\)", "edit\\)", "bootleg", "ремикс", "рэмикс", "mashup", "rework", "\\(.*\\b(?:vip|flip)\\b")
    private val liveRe = word("live", "лайв", "концерт", "unplugged", "в прямом эфире", "live at", "live from")

    // ───── категории «Настроения и жанры» / названия плейлистов ─────
    private data class CatRule(val re: Regex, val tags: Map<String, Float>)

    private val categoryRules: List<CatRule> = listOf(
        CatRule(kw("focus", "concentrat", "study", "фокус", "концентр", "учеб", "работ"), mapOf(Tags.ACT_WORK to 1f, Tags.MOOD_CALM to 0.4f, Tags.INSTRUMENTAL to 0.4f)),
        CatRule(kw("workout", "gym", "training", "running", "тренир", "спорт", "бег", "качалк", "fitness"), mapOf(Tags.ACT_WORKOUT to 1f, Tags.MOOD_ENERGETIC to 0.8f)),
        CatRule(kw("sleep", "bedtime", "сон", "засып", "колыбел"), mapOf(Tags.ACT_SLEEP to 1f, Tags.MOOD_CALM to 0.8f, Tags.INSTRUMENTAL to 0.4f)),
        CatRule(kw("commute", "driving", "road trip", "road", "travel", "в дороге", "дорог", "поездк", "путешеств"), mapOf(Tags.ACT_ROAD to 1f, Tags.MOOD_HAPPY to 0.4f, Tags.MOOD_ENERGETIC to 0.4f)),
        CatRule(kw("wake", "morning", "good morning", "утр", "просып"), mapOf(Tags.ACT_WAKE_UP to 1f, Tags.MOOD_CALM to 0.4f, Tags.MOOD_HAPPY to 0.5f)),
        CatRule(kw("chill", "relax", "calm", "спокой", "расслаб", "умиротвор"), mapOf(Tags.MOOD_CALM to 1f)),
        CatRule(kw("energi", "party", "dance", "pump", "бодр", "энерг", "вечерин", "танц", "club"), mapOf(Tags.MOOD_ENERGETIC to 1f)),
        CatRule(kw("feel good", "feel-good", "happy", "весел", "радост", "позитив", "summer", "лето"), mapOf(Tags.MOOD_HAPPY to 1f)),
        CatRule(kw("sad", "грустн", "heartbreak", "broken", "меланхол", "депресс", "sadness", "тоск"), mapOf(Tags.MOOD_SAD to 1f)),
        CatRule(kw("romance", "love", "романт", "любов"), mapOf(Tags.MOOD_CALM to 0.5f, "genre:romance" to 0.5f)),
        CatRule(word("rock", "рок", "рок-н-ролл"), mapOf("genre:rock" to 1f)),
        CatRule(word("pop", "поп", "поп-музыка"), mapOf("genre:pop" to 1f)),
        CatRule(kw("hip-?hop", "rap", "рэп", "хип-?хоп", "trap", "трэп"), mapOf("genre:hiphop" to 1f)),
        CatRule(kw("electronic", "electro", "edm", "techno", "house", "электрон", "техно", "хаус", "trance", "транс"), mapOf("genre:electronic" to 1f)),
        CatRule(kw("jazz", "джаз"), mapOf("genre:jazz" to 1f)),
        CatRule(kw("classical", "классик", "orchestral"), mapOf("genre:classical" to 1f, Tags.INSTRUMENTAL to 0.5f)),
        CatRule(kw("metal", "метал", "hard rock", "хард-?рок"), mapOf("genre:metal" to 1f)),
        CatRule(kw("folk", "фолк", "country", "кантри"), mapOf("genre:folk" to 1f)),
        CatRule(kw("reggae", "регги", "blues", "блюз"), mapOf("genre:blues" to 1f)),
        CatRule(kw("r&b", "rnb", "soul", "соул", "r'n'b"), mapOf("genre:rnb" to 1f)),
        CatRule(kw("punk", "панк", "indie", "инди", "alternative", "альтернатив"), mapOf("genre:indie" to 1f)),
        CatRule(kw("latin", "латин", "reggaeton", "реггатон"), mapOf("genre:latin" to 1f, "lang:es" to 0.8f, Tags.LANG_FOREIGN to 0.8f)),
        CatRule(kw("шансон", "chanson"), mapOf("genre:chanson" to 1f)),
        CatRule(kw("ambient", "амбиент"), mapOf("genre:ambient" to 1f, Tags.INSTRUMENTAL to 0.5f, Tags.MOOD_CALM to 0.5f)),
        CatRule(kw("lo-?fi"), mapOf("genre:lofi" to 1f, Tags.MOOD_CALM to 0.6f, Tags.INSTRUMENTAL to 0.4f)),
        CatRule(kw("k-?pop", "корей", "korean"), mapOf("genre:pop" to 0.6f, "lang:ko" to 0.8f, Tags.LANG_FOREIGN to 0.8f)),
        CatRule(kw("j-?pop", "japan", "яп[оа]н", "anime", "аниме"), mapOf("lang:ja" to 0.8f, Tags.LANG_FOREIGN to 0.8f)),
        CatRule(kw("русск", "russian", "наш[ае]? "), mapOf(Tags.LANG_RU to 0.8f)),
        CatRule(kw("зарубеж", "иностран", "foreign", "international", "western", "английск"), mapOf(Tags.LANG_FOREIGN to 0.8f)),
    )

    /** Теги по названию категории/плейлиста (веса 0..1, без масштабирования по источнику). */
    fun categoryTags(title: String): Map<String, Float> {
        val out = HashMap<String, Float>()
        for (r in categoryRules) {
            if (r.re.containsMatchIn(title)) for ((t, w) in r.tags) out[t] = maxOf(out[t] ?: 0f, w)
        }
        return out
    }

    fun keywordMoodTags(text: String): Map<String, Float> {
        val out = HashMap<String, Float>()
        for ((tag, re) in moodKeywords) if (re.containsMatchIn(text)) out[tag] = 1f
        return out
    }

    fun instrumentalScore(text: String): Float {
        var rest = 1f
        for ((re, w) in instrumentalKeywords) if (re.containsMatchIn(text)) rest *= (1f - w)
        return 1f - rest
    }

    // ───── язык по скрипту ─────

    data class ScriptLang(val code: String, val conf: Float)

    /** Определение языка по скрипту названия (вес ×2) и артистов. null — букв нет. */
    fun scriptLang(title: String, artists: String, cfg: WaveConfig): ScriptLang? {
        var cyr = 0.0; var lat = 0.0; var hangul = 0.0; var kana = 0.0; var han = 0.0; var heb = 0.0; var arab = 0.0; var other = 0.0
        var ukr = false; var bel = false; var rus = false; var ukrOrBelMark = false
        var cyrArtist = false
        fun scan(s: String, w: Double, isArtist: Boolean) {
            for (ch in s) {
                if (!ch.isLetter()) continue
                val c = ch.code
                when {
                    c in 0x0400..0x052F -> {
                        cyr += w
                        if (isArtist) cyrArtist = true
                        when (ch.lowercaseChar()) {
                            'ґ', 'є', 'ї' -> ukr = true
                            'ў' -> bel = true
                            'ы', 'э', 'ъ', 'ё' -> rus = true
                            'і' -> ukrOrBelMark = true // украинская/белорусская; русская «ы э ъ ё» перевешивает
                        }
                    }
                    c in 0xAC00..0xD7AF || c in 0x1100..0x11FF || c in 0x3130..0x318F -> hangul += w
                    c in 0x3040..0x30FF -> kana += w
                    c in 0x4E00..0x9FFF -> han += w
                    c in 0x0590..0x05FF -> heb += w
                    c in 0x0600..0x06FF -> arab += w
                    c < 0x0250 || c in 0x1E00..0x1EFF -> lat += w
                    else -> other += w
                }
            }
        }
        scan(title, 2.0, false)
        scan(artists, 1.0, true)
        val total = cyr + lat + hangul + kana + han + heb + arab + other
        if (total <= 0.0) return null
        fun share(x: Double) = x / total
        return when {
            share(cyr) >= 0.5 -> {
                val code = when {
                    ukr -> "uk"
                    bel -> "be"
                    ukrOrBelMark && !rus -> "uk"
                    else -> "ru"
                }
                val conf = if (cyrArtist && share(cyr) > 0.8) cfg.tagWeightScript + 0.15 else cfg.tagWeightScript
                ScriptLang(code, conf.toFloat().coerceAtMost(1f))
            }
            share(hangul) >= 0.5 -> ScriptLang("ko", cfg.tagWeightScript.toFloat())
            share(kana) + share(han) >= 0.5 -> if (kana > 0) ScriptLang("ja", cfg.tagWeightScript.toFloat()) else ScriptLang("zh", cfg.tagWeightScript.toFloat())
            share(heb) >= 0.5 -> ScriptLang("he", cfg.tagWeightScript.toFloat())
            share(arab) >= 0.5 -> ScriptLang("ar", cfg.tagWeightScript.toFloat())
            share(lat) >= 0.5 -> ScriptLang("foreign", cfg.tagWeightScriptForeign.toFloat())
            else -> null
        }
    }

    // ───── нормализованный ключ для дедупа версий ─────

    private val noiseBracket = Regex(
        "\\s*[(\\[][^)\\]]*(?:official|video|audio|lyric|lyrics|\\bhd\\b|\\bhq\\b|4k|remaster|visuali[sz]er|клип|официальн|аудио|текст|explicit|clean|mv)[^)\\]]*[)\\]]",
        RegexOption.IGNORE_CASE,
    )
    private val trailingRemaster = Regex("\\s*[-–—]\\s*(?:\\d{4}\\s+)?remaster(?:ed)?(?:\\s+\\d{4})?\\s*$", RegexOption.IGNORE_CASE)
    private val nonWord = Regex("[^\\p{L}\\p{N}]+")

    fun normalizeTitle(title: String): String {
        var t = title
        t = noiseBracket.replace(t, "")
        t = trailingRemaster.replace(t, "")
        return nonWord.replace(t.lowercase(), " ").trim()
    }

    fun normKey(title: String, artistName: String): String =
        nonWord.replace(artistName.lowercase(), " ").trim() + "|" + normalizeTitle(title)

    fun artistKeyOf(track: Track): String {
        val a = track.artists.firstOrNull()
        return a?.id ?: "n:" + nonWord.replace((a?.name ?: "").lowercase(), " ").trim()
    }

    // ───── сборка метаданных ─────

    /**
     * @param artistLang подсказка языка по артисту ("ru"/"foreign"/null) — голосование по его трекам.
     */
    fun build(
        track: Track,
        cfg: WaveConfig,
        now: Long,
        labels: List<TagLabel> = emptyList(),
        year: Int? = null,
        artistLang: String? = null,
    ): TrackMeta {
        val artistName = track.artists.firstOrNull()?.name ?: ""
        val text = track.title + " " + (track.album?.title ?: "")
        val entries = ArrayList<TagEntry>()

        val script = scriptLang(track.title, track.artistsText, cfg)
        var langEntries = ArrayList<TagEntry>()
        if (script != null) {
            if (script.code == "ru") langEntries += TagEntry(Tags.LANG_RU, TagSource.SCRIPT, script.conf)
            else {
                langEntries += TagEntry(Tags.LANG_FOREIGN, TagSource.SCRIPT, script.conf)
                if (script.code != "foreign") langEntries += TagEntry("lang:${script.code}", TagSource.SCRIPT, script.conf)
            }
        }
        // Артист-уровень: слабый скрипт (латиница) уступает языку артиста.
        if (artistLang != null && (script == null || script.conf < cfg.tagWeightScript.toFloat() || script.code == "foreign")) {
            langEntries = ArrayList()
            if (artistLang == "ru") langEntries += TagEntry(Tags.LANG_RU, TagSource.ARTIST_LANG, cfg.tagWeightArtistLang.toFloat())
            else langEntries += TagEntry(Tags.LANG_FOREIGN, TagSource.ARTIST_LANG, cfg.tagWeightArtistLang.toFloat())
        }
        entries += langEntries

        val kwf = cfg.tagWeightKeyword.toFloat()
        for ((tag, _) in keywordMoodTags(text)) entries += TagEntry(tag, TagSource.KEYWORD, kwf)
        val instr = instrumentalScore(text)
        if (instr > 0f) entries += TagEntry(Tags.INSTRUMENTAL, TagSource.KEYWORD, instr)
        if (seasonalRe.containsMatchIn(text)) entries += TagEntry(Tags.SEASONAL, TagSource.KEYWORD, 1f)

        for (label in labels) {
            val w = if (label.source == TagSource.MOOD_PL) cfg.tagWeightMoodPl.toFloat() else kwf
            for ((tag, rel) in categoryTags(label.text)) entries += TagEntry(tag, label.source, (rel * w).coerceAtMost(1f))
        }
        val remix = remixRe.containsMatchIn(track.title)
        val live = liveRe.containsMatchIn(track.title)
        return TrackMeta(
            track = track,
            artistKey = artistKeyOf(track),
            artistName = artistName,
            albumId = track.album?.id,
            normKey = normKey(track.title, artistName),
            year = year,
            tagEntries = entries,
            isRemix = remix,
            isLive = live,
            fetchedAt = now,
        )
    }

    /**
     * Пропагация по радио (RADIO_PROP): трекам без тегов настроения/занятия/жанра добавляем усреднённые
     * теги размеченных соседей × [WaveConfig.tagWeightRadioProp]. [anchor] — метаданные seed-трека (если известны).
     */
    fun propagate(metas: List<TrackMeta>, anchor: TrackMeta?, cfg: WaveConfig): List<TrackMeta> {
        val tagged = ArrayList<Map<String, Float>>()
        anchor?.let { a -> a.tags.filterKeys(Tags::isPropagatable).takeIf { it.isNotEmpty() }?.let(tagged::add) }
        for (m in metas) m.tags.filterKeys(Tags::isPropagatable).takeIf { it.isNotEmpty() }?.let(tagged::add)
        if (tagged.size < cfg.radioPropMinTagged) return metas
        val sum = HashMap<String, Float>()
        for (t in tagged) for ((k, v) in t) sum[k] = (sum[k] ?: 0f) + v
        val avg = sum.mapValues { it.value / tagged.size }.filterValues { it >= 0.1f }
        if (avg.isEmpty()) return metas
        val f = cfg.tagWeightRadioProp.toFloat()
        return metas.map { m ->
            if (m.tags.keys.any(Tags::isPropagatable)) m
            else m.withExtraTags(avg.map { (k, v) -> TagEntry(k, TagSource.RADIO_PROP, (v * f).coerceAtMost(1f)) })
        }
    }
}
