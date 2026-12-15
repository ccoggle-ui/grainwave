// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.guide

import app.grainwave.livetv.api.GuideProgrammeDto
import java.util.Locale

/** Canonical guide genres used to color EPG programme cells. */
enum class GuideGenre {
    MOVIES,
    SPORTS,
    NEWS,
    KIDS,
    SERIES,
    MUSIC,
    DOCUMENTARY,
}

/**
 * Returns `true` when any category in [categories] contains the `"sport"` keyword
 * (case-insensitive). Shared between [guideGenreOf] and the TV guide live-sports cell tint.
 */
fun guideIsSports(categories: List<String>): Boolean =
    categories.any(::containsSportKeyword)

/**
 * Returns `true` when [programme] matches the live-sports keyword check on its categories.
 */
fun guideIsSports(programme: GuideProgrammeDto): Boolean =
    guideIsSports(programme.category)

/**
 * Maps a programme's [categories] (and optional [title] fallback for sports) to a [GuideGenre],
 * or `null` when unknown.
 *
 * Matching is case-insensitive, trims whitespace, and checks genres across all categories in fixed
 * priority order so compound or multi-tag labels resolve predictably:
 * `KIDS -> SPORTS -> NEWS -> DOCUMENTARY -> MUSIC -> MOVIES -> SERIES`.
 *
 * For example, `"Children's movie"` resolves to [GuideGenre.KIDS], `"Sports news"` resolves to
 * [GuideGenre.SPORTS], and `"Movie / Drama"` resolves to [GuideGenre.MOVIES]. When no bundled
 * category matches, [guideIsSports] is reused on [categories] and [title] as a sports fallback.
 */
fun guideGenreOf(categories: List<String>, title: String? = null): GuideGenre? {
    var bestIndex = Int.MAX_VALUE
    for (raw in categories) {
        val tokens = tokenizeCategory(raw)
        if (tokens.isEmpty()) continue
        for (i in 0 until minOf(bestIndex, GENRE_RULES.size)) {
            if (matchesRule(tokens, GENRE_RULES[i])) {
                bestIndex = i
                break
            }
        }
        if (bestIndex == 0) return GENRE_RULES[0].genre
    }
    if (bestIndex < GENRE_RULES.size) {
        return GENRE_RULES[bestIndex].genre
    }
    if (guideIsSports(categories)) return GuideGenre.SPORTS
    if (!title.isNullOrBlank() && containsSportKeyword(title)) return GuideGenre.SPORTS
    return null
}

/** Convenience overload mapping [GuideProgrammeDto.category] and [GuideProgrammeDto.title]. */
fun guideGenreOf(programme: GuideProgrammeDto): GuideGenre? =
    guideGenreOf(programme.category, programme.title)

private fun containsSportKeyword(text: String): Boolean =
    text.contains("sport", ignoreCase = true)

private fun tokenizeCategory(raw: String): List<String> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return emptyList()
    val lower = trimmed.lowercase(Locale.ROOT)
    val tokens = ArrayList<String>(4)
    var start = -1
    for (i in 0 until lower.length) {
        if (lower[i].isLetterOrDigit()) {
            if (start < 0) start = i
        } else if (start >= 0) {
            tokens.add(lower.substring(start, i))
            start = -1
        }
    }
    if (start >= 0) {
        tokens.add(lower.substring(start))
    }
    return tokens
}

private fun matchesRule(tokens: List<String>, rule: GenreRule): Boolean {
    for (token in tokens) {
        if (token in rule.exactTokens) {
            if (rule.genre == GuideGenre.DOCUMENTARY && token == "science" && "fiction" in tokens) {
                continue
            }
            return true
        }
        for (prefix in rule.prefixes) {
            if (token.startsWith(prefix)) {
                if (rule.genre == GuideGenre.SPORTS &&
                    (token.startsWith("sportsman") ||
                        token.startsWith("sportswoman") ||
                        token.startsWith("sportswear"))
                ) {
                    continue
                }
                return true
            }
        }
    }
    if (rule.phrases.isNotEmpty() && tokens.size >= 2) {
        for (i in 0 until tokens.size - 1) {
            val pair = "${tokens[i]} ${tokens[i + 1]}"
            if (pair in rule.phrases) return true
        }
    }
    return false
}

private class GenreRule(
    val genre: GuideGenre,
    val exactTokens: Set<String>,
    val prefixes: List<String> = emptyList(),
    val phrases: Set<String> = emptySet(),
)

// Fixed priority order: KIDS > SPORTS > NEWS > DOCUMENTARY > MUSIC > MOVIES > SERIES.
private val GENRE_RULES: List<GenreRule> = listOf(
    GenreRule(
        genre = GuideGenre.KIDS,
        exactTokens = setOf(
            "kid", "kids", "child", "children", "childrens", "youth", "cartoon", "cartoons",
            "animation", "animated", "preschool", "toddler", "juvenile",
            "kinder", "kindersendung", "kinderprogramm", "zeichentrick", "trickfilm",
            "jeunesse", "enfant", "enfants",
            "infantil", "niños", "ninos",
            "bambini", "ragazzi", "cartoni", "animazione",
            "kinderen", "jeugd", "tekenfilm", "tekenfilms", "animatie",
            "crianças", "criancas",
            "barn", "børn", "born", "ungdom", "lasten", "lastenohjelmat",
        ),
        prefixes = listOf(
            "kinder", "jugend", "jeunesse", "infantil", "bambin", "barne", "barnprogram", "lasten",
        ),
        phrases = setOf(
            "dessin animé", "dessins animés", "dessin anime", "dessins animes",
            "dibujos animados", "cartoni animati", "desenhos animados",
            "barne tv", "børne tv", "borne tv",
        ),
    ),
    GenreRule(
        genre = GuideGenre.SPORTS,
        exactTokens = setOf(
            "sport", "sports", "sporting", "esport", "esports",
            "motorsport", "motorsports", "watersport", "watersports", "wintersport", "wintersports",
            "deporte", "deportes", "esporte", "esportes", "desporto", "desportos",
            "idrott", "idrett", "urheilu",
            "football", "soccer", "basketball", "baseball", "hockey", "tennis", "golf",
            "cricket", "rugby", "boxing", "mma", "ufc", "wrestling", "racing", "nascar", "f1",
            "olympics", "olympic", "athletics", "cycling", "swimming", "skiing", "volleyball",
            "handball", "lacrosse", "softball", "badminton", "snooker", "darts", "rodeo",
            "fußball", "fussball", "fútbol", "futbol", "calcio", "voetbal", "futebol",
            "fotboll", "fotball", "fodbold",
        ),
        prefixes = listOf("sport", "deport", "esport", "desport", "idrott", "idrett", "urheil"),
        phrases = setOf(
            "table tennis", "ice hockey", "american football", "martial arts",
            "motor sports", "horse racing", "auto racing",
        ),
    ),
    GenreRule(
        genre = GuideGenre.NEWS,
        exactTokens = setOf(
            "news", "newscast", "weather", "politics", "business", "finance", "financial", "headlines",
            "nachrichten", "aktuelles", "tagesgeschehen",
            "actualités", "actualites", "information", "informations", "journal", "info",
            "noticias", "notícias", "informativos", "informativo", "actualidad", "telediario",
            "notizie", "informazione", "telegiornale", "attualità", "attualita", "notiziario",
            "nieuws", "actualiteiten", "journaal",
            "jornalismo", "telejornal", "atualidades",
            "nyheter", "nyheder", "aktuellt", "uutiset",
        ),
        prefixes = listOf("nachricht", "actualit", "notic", "notizi", "nieuws", "nyhet", "uutis"),
        phrases = setOf(
            "current affairs", "public affairs", "breaking news", "morning news", "evening news",
            "journal télévisé", "journal televise",
        ),
    ),
    GenreRule(
        genre = GuideGenre.DOCUMENTARY,
        exactTokens = setOf(
            "documentary", "documentaries", "factual", "science", "nature", "wildlife",
            "history", "historical", "biography", "educational", "education", "technology",
            "investigative",
            "dokumentation", "doku", "dokumentarfilm", "reportage", "wissenschaft", "natur",
            "geschichte", "bildung",
            "documentaire", "documentaires", "histoire", "éducation", "découverte", "decouverte",
            "documental", "documentales", "educación", "educacion", "ciencia",
            "documentario", "documentari", "scienza", "educazione", "storia",
            "wetenschap", "educatie",
            "documentário", "documentários", "educação", "educacao", "ciência",
            "dokumenter", "dokumentär", "dokumentar", "dokumentti",
            "fakta", "vetenskap", "vitenskap", "videnskab", "tiede",
        ),
        prefixes = listOf("documenta", "dokument", "docu"),
        phrases = setOf("factual topics", "true crime"),
    ),
    GenreRule(
        genre = GuideGenre.MUSIC,
        exactTokens = setOf(
            "music", "musics", "musician", "musicians", "concert", "concerts",
            "ballet", "dance", "opera", "opéra", "jazz", "rock", "pop", "classical",
            "symphony", "karaoke",
            "musik", "konzert", "oper", "ballett", "tanz", "schlager",
            "musique", "danse",
            "música", "musica", "concierto", "danza",
            "concerto", "muziek", "dans", "musikk", "musiikki", "konsert",
        ),
        prefixes = listOf("musik", "musiik", "muziek"),
        phrases = setOf("music video", "music videos", "show musical"),
    ),
    GenreRule(
        genre = GuideGenre.MOVIES,
        exactTokens = setOf(
            "movie", "movies", "film", "films", "cinema", "cinéma", "cine", "bioscoop", "kino",
            "spielfilm", "fernsehfilm", "kinofilm", "langfilm", "téléfilm",
            "película", "pelicula", "películas", "peliculas", "largometraje",
            "lungometraggio", "filme", "filmes", "spelfilm", "spillefilm", "elokuva", "elokuvat",
        ),
        prefixes = listOf(
            "spielfilm", "fernsehfilm", "kinofilm", "langfilm", "televisiefilm",
            "pelicul", "películ",
        ),
        phrases = setOf(
            "feature film", "tv movie", "tv film", "made for tv", "long métrage", "long metrage",
        ),
    ),
    GenreRule(
        genre = GuideGenre.SERIES,
        exactTokens = setOf(
            "series", "serie", "séries", "serier", "sarja", "sarjat",
            "sitcom", "sitcoms", "soap", "soaps", "drama", "dramas", "comedy", "comedies",
            "crime", "mystery", "thriller", "horror", "action", "adventure", "scifi", "fantasy",
            "romance", "romantic", "reality", "variety", "anthology", "miniseries", "episodic",
            "anime", "entertainment",
            "serien", "unterhaltung", "komödie", "komodie", "krimi", "telenovela", "novela",
            "feuilleton", "divertissement", "comédie", "comedie", "comedia", "entretenimiento",
            "commedia", "fiction", "intrattenimento", "telefilm", "amusement", "vermaak",
            "komedie", "entretenimento", "underhållning", "underholdning", "viihde",
        ),
        prefixes = listOf("miniseri", "telenovel"),
        phrases = setOf(
            "tv series", "tv show", "tv shows", "soap opera", "talk show", "game show",
            "reality tv", "variety show", "science fiction", "sci fi", "mini series",
            "serie tv", "tv serie",
        ),
    ),
)
