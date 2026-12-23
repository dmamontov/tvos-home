package com.dmamontov.tvoshome

import java.io.File
import java.lang.reflect.Modifier
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** Link tvOS Home against the SDK without running Android initializers or contacting a device. */
object HomeBindingsTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val loader = HomeBindingsTest::class.java.classLoader
        fun load(name: String) = Class.forName(name, false, loader)
        val classes = File(args[0])
        var linked = 0
        for (file in classes.walkTopDown()) {
            if (file.extension != "class") continue
            val name = file.relativeTo(classes).invariantSeparatorsPath.removeSuffix(".class").replace('/', '.')
            val type = load(name)
            type.declaredMethods
            type.declaredFields
            linked++
        }
        check(linked > 0)

        val manifest = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(args[1])).documentElement
        val pkg = manifest.getAttribute("package")
        check(pkg == "com.dmamontov.tvoshome") { "Unexpected application ID: $pkg" }
        check(MainActivity::class.java.name == "$pkg.MainActivity")
        val application = manifest.getElementsByTagName("application").item(0) as Element
        check(application.getAttribute("android:label") == "tvOS Home")
        check(application.getAttribute("android:process").isEmpty())
        val receiverComponents = mutableListOf<String>()
        val components = mapOf(
            "activity" to android.app.Activity::class.java,
            "service" to android.app.Service::class.java,
            "receiver" to android.content.BroadcastReceiver::class.java,
            "provider" to android.content.ContentProvider::class.java
        )
        var count = 0
        for ((tag, parent) in components) {
            val declarations = application.getElementsByTagName(tag)
            for (i in 0 until declarations.length) {
                val element = declarations.item(i) as Element
                val name = element.getAttribute("android:name")
                if (name == ".SelectedFileProvider") {
                    check(element.getAttribute("android:authorities") == "$pkg.selected")
                    check(element.getAttribute("android:exported") == "false")
                    check(element.getAttribute("android:grantUriPermissions") == "true")
                }
                if (name == ".AirPlayActivity") {
                    check(element.getAttribute("android:taskAffinity") == "$pkg.airplay")
                }
                if (name == ".AssistButtonActivity") {
                    check(element.getAttribute("android:enabled") == "false")
                    check(element.getAttribute("android:permission") == "android.permission.BIND_VOICE_INTERACTION")
                    check(element.getAttribute("android:noHistory") == "true")
                }
                val process = element.getAttribute("android:process")
                if (process == AirPlayLifetime.PROCESS || process == pkg + AirPlayLifetime.PROCESS) {
                    receiverComponents.add(name)
                }
                val type = load(if (name.startsWith('.')) pkg + name else name)
                check(parent.isAssignableFrom(type)) { name }
                check(Modifier.isPublic(type.modifiers) && !Modifier.isAbstract(type.modifiers)) { name }
                type.getConstructor()
                count++
            }
        }
        check(count > 0)
        val receivers = application.getElementsByTagName("receiver")
        check(receivers.length == 1 && (receivers.item(0) as Element)
            .getAttribute("android:name") == ".present.BootReceiver")
        check(receiverComponents == listOf(".AirPlayActivity")) { "Receiver must own its private process" }
        // These names are used by the offscreen render probes. Moving a method to
        // a Kotlin companion can otherwise break reflection without a compile error.
        val scene = Scenes.SceneView::class.java.getDeclaredMethod(
            "loadScene", android.content.Context::class.java, String::class.java, Boolean::class.javaPrimitiveType
        )
        check(Modifier.isStatic(scene.modifiers))
        scene.returnType.getDeclaredMethod("recycle")
        Scenes.FrameRenderer::class.java.getDeclaredMethod(
            "render", scene.returnType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
        )
        val capture = RecentCapture::class.java
        check(Modifier.isStatic(capture.getDeclaredField("active").modifiers))
        for (field in listOf("codec", "worker", "frames", "compactHot")) capture.getDeclaredField(field)
        capture.getDeclaredMethod("compact", String::class.java, RecentCapture.Picture::class.java)
        RecentPreview::class.java.getDeclaredMethod("metadata", android.media.MediaMetadata::class.java)
        for (field in listOf("cover", "playback")) RecentPreview::class.java.getDeclaredField(field)
        VolumeReader::class.java.getDeclaredField("bytes")
        FilesActivity.Item::class.java.getDeclaredField("detail")
        println("Linked $linked home classes and checked $count Android components without initialization")
    }
}
