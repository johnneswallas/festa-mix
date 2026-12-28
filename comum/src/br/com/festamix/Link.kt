package br.com.festamix

/** Link do YouTube: música, playlist ou os dois. */
data class Link(val video: String?, val list: String?) {
    companion object {
        private val HOST = Regex("""^(?:https?://)?(?:(?:www|m|music)\.)?(youtube\.com|youtu\.be)/(\S*)$""", RegexOption.IGNORE_CASE)
        private val ID = Regex("[A-Za-z0-9_-]{11}")

        /** Devolve null quando o texto é uma busca comum. */
        fun parse(text: String): Link? {
            val (host, rest) = HOST.find(text.trim())?.destructured ?: return null
            val path = rest.substringBefore('?').substringBefore('#').trim('/')
            val args = rest.substringAfter('?', "").substringBefore('#').split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
            val video = when {
                host.equals("youtu.be", true) -> path
                path.substringBefore('/') in setOf("shorts", "live", "embed") -> path.substringAfter('/', "")
                else -> args["v"]
            }?.takeIf { ID.matches(it) }
            val list = args["list"]?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{2,}")) }
            return Link(video, list)
        }
    }
}
