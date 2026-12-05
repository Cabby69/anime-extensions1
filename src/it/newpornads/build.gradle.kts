import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

yuzono {
    name = "NewPornAds"
    versionCode = 5
    contentWarning = ContentWarning.NSFW
    libVersion = "16"

    source {
        lang = "it"
        baseUrl = "https://new-porn-ads.com"
    }
}

dependencies {
    implementation(project(":lib:streamtapeextractor"))
    implementation(project(":lib:doodextractor"))
    implementation(project(":lib:vidhideextractor"))
    implementation(project(":lib:vidguardextractor"))
}
