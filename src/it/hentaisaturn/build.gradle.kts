import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

yuzono {
    name = "Hentai Saturn"
    versionCode = 1
    contentWarning = ContentWarning.NSFW
    libVersion = "15"

    source {
        name = "HentaiSaturn"
        lang = "it"
        baseUrl = "https://www.hentaisaturn.tv/"
    }
}
