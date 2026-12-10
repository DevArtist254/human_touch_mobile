package devartist.art.human_touch

interface Platform {
    val name: String
}

expect fun getPlatform(): Platform
