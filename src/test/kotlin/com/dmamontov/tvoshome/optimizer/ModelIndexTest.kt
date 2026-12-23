package com.dmamontov.tvoshome

import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.ArrayList
import java.util.Arrays
import java.util.HashSet
import java.util.IdentityHashMap
import java.util.Locale
import java.util.Random
import java.util.zip.ZipFile

/** Reads only the bundled catalog. No package manager, ADB commands or profile changes. */
object ModelIndexTest {
    fun check(ok: Boolean, label: String) {
        if (!ok) throw AssertionError(label)
    }

    private fun same(actual: CleanYourTv.ModelEntry?, ref: CleanYourTv.ModelEntry?) {
        if (ref == null) {
            check(actual == null, "skipped line")
            return
        }
        check(
            (
                actual != null && actual.slug == ref.slug && actual.title == ref.title &&
                    actual.headerMeta == ref.headerMeta && actual.packages == ref.packages
                ),
            ref.slug
        )
    }

    private fun filters(models: MutableList<CleanYourTv.ModelEntry>) {
        val large = String(CharArray(1100)).replace('\u0000', 'Z')
        val apps = ArrayList<CleanYourTv.DebloatItem>()
        val labels = arrayOf<String>("Телевизор", "РазъЁМ", "İstanbul", "ΟΣ", "Google TV", "SONY", "テレビ", large)
        for (i in 0..96) {
            val label = labels[i % labels.size]
            apps.add(CleanYourTv.DebloatItem("test.App" + i, label, "hidden text", false, i % 2 == 0))
            models.add(CleanYourTv.ModelEntry("id-" + i, label, "Brand: ТВ", Arrays.asList<String>("one", "two")))
        }
        check(
            ModelIndex.models(models, null) === models && ModelIndex.apps(apps, "\t ") === apps,
            "unfiltered view"
        )
        for (raw in arrayOf<String>("", " Xiaomi ", "Sony", "abc", "BRAND", "ТВ", "google tv", "Ё", "app3", "app31", "app63", "App96", "hidden text", "テ", "i\u0307", "ος", "z", large)) {
            val q = raw.trim({ it <= ' ' }).lowercase(Locale.US)
            val expected = ArrayList<CleanYourTv.ModelEntry>()
            for (item in models) {
                if ((
                    item.slug.lowercase(Locale.US).contains(q) || item.title.lowercase(Locale.US).contains(q) ||
                        item.headerMeta.lowercase(Locale.US).contains(q)
                    )
                )
                    expected.add(item)
            }
            check(ModelIndex.models(models, raw) == expected, "model filter")
            val matched = ArrayList<CleanYourTv.DebloatItem>()
            for (app in apps) {
                if ((app.appLabel!!.lowercase(Locale.US).contains(q) || app.pkg.lowercase(Locale.US).contains(q)))
                    matched.add(app)
            }
            check(ModelIndex.apps(apps, raw) == matched, "app filter")
        }
        for (item in models)
            check(
                ModelIndex.caption(item, "пакетов") == (
                    "[" + item.slug + "]  •  " +
                        item.packages.size + " пакетов"
                    ),
                "model caption"
            )
        check(ModelIndex.caption(models.get(0), large)!!.endsWith(" " + large), "long translation")
    }

    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        val parser = ModelIndex()
        val models = ArrayList<CleanYourTv.ModelEntry>()
        val refs = IdentityHashMap<String, Boolean>()
        val names = HashSet<String>()
        var profiles = 0
        var count = 0
        var comparisons = 0
        ZipFile(args[0]).use({ z ->
            BufferedReader(
                InputStreamReader(
                    z.getInputStream(z.getEntry("assets/cleanyourtv/index.txt")),
                    StandardCharsets.UTF_8
                )
            ).use({ reader ->
                val line: String
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) continue
                    if (NativeCore.READY) check(line.length <= 16384, "row limit")
                    val item = parser.read(line)
                    same(item, ModelIndex.readFallback(line))
                    models.add(item!!)
                    profiles++
                    for (pkg in item.packages) {
                        names.add(pkg)
                        refs.put(pkg, true)
                        count++
                    }
                    val slug = item.slug.lowercase(Locale.US)
                    val title = item.title.lowercase(Locale.US)
                    val meta = item.headerMeta.lowercase(Locale.US)
                    for (model in arrayOf<String>(slug, "mitv-mssp1", "bravia", slug.substring(slug.lastIndexOf('-') + 1), "")) {
                        val query = ModelIndex.Query(
                            "xiaomi-" + model,
                            model,
                            model,
                            "rk3566",
                            "mssp1",
                            Arrays.asList<String>("mi", "xiaomi", "sony", "philips"),
                            Arrays.asList<String>(model, "android", "mssp1", "android")
                        )
                        check(query.rank(item) == query.rankFallback(slug, title, meta), "hardware " + slug)
                        comparisons++
                    }
                }
            })
        })
        check(profiles > 300 && count > 9000, "catalog completeness")
        filters(models)
        if (NativeCore.READY) check(names.size == refs.size, "duplicate package string")
        for (row in arrayOf<String>("", "invalid", "x\t\t\t", " name \t a\tb\t, Aa,BB,,Aa, \ttail", "ТВ\t电视\t🌽\tcom.x,com.y", "a\tb\tc\t" + String(CharArray(257)).replace('\u0000', 'x')))
            same(parser.read(row), ModelIndex.readFallback(row))
        val random = Random(110)
        for (i in 0..4999) {
            val total = 1 + random.nextInt(200)
            val match = random.nextInt(total + 1)
            val model = random.nextInt(total + 1)
            val oem = random.nextInt(Math.min(match, model) + 1)
            val family = random.nextBoolean()
            val hits = random.nextInt(8)
            check((ModelIndex.score(match, total, oem, model, family, hits) == ModelIndex.scoreFallback(match, total, oem, model, family, hits)), "similarity")
        }
        println(
            (
                "Models=" + profiles + " packages=" + count + " unique=" + names.size +
                    " objects=" + refs.size + " scores=" + (comparisons + 5000) + " native=" + NativeCore.READY
                )
        )
    }
}
