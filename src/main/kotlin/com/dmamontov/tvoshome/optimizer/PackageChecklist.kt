package com.dmamontov.tvoshome

import java.io.BufferedReader
import java.io.IOException
import java.io.PushbackReader
import java.io.Reader

/** Reads only the model asset. Platform visibility and package checks stay in CleanYourTv. */
class PackageChecklist(private val activePkgComments: MutableMap<String, String>, private val optionalPkgComments: MutableMap<String, String>) {
    private var currentSection: String = ""

    @Throws(IOException::class)
    fun read(source: Reader) {
        if (!NativeCore.READY) {
            readFallback(BufferedReader(source))
            return
        }
        // Carry only the last unfinished line. Heading, name and description
        // offsets are relative to the beginning of this native call.
        val block = CharArray(2048)
        val spans = IntArray(1 + 64 * 5)
        var end = 0
        while (true) {
            val n = source.read(block, end, block.size - end)
            if (n > 0) end += n
            var start = 0
            while (start < end) {
                val consumed = NativeCore.checklistRows(block, start, end, n < 0, spans)
                if (consumed <= 0) {
                    if (consumed == 0 && n > 0 && end - start < block.size) break
                    // A line longer than the block must not be processed as
                    // several independent package names. Replay the entire tail.
                    val tail = PushbackReader(source, end - start)
                    tail.unread(block, start, end - start)
                    readFallback(BufferedReader(tail))
                    return
                }
                var i = 0
                var at = 1
                while (i < spans[0]) {
                    val name = String(block, start + spans[at + 1], spans[at + 2])
                    if (spans[at] == HEADING) {
                        currentSection = name
                    } else {
                        val desc = if (spans[at + 4] == 0)
                            currentSection
                        else
                            String(block, start + spans[at + 3], spans[at + 4])
                        (if (spans[at] == ACTIVE) activePkgComments else optionalPkgComments).put(name, desc)
                    }
                    ++i
                    at += 5
                }
                start += consumed
            }
            if (n < 0) return
            end -= start
            if (start > 0 && end > 0) System.arraycopy(block, start, block, 0, end)
        }
    }

    @Throws(IOException::class)
    fun readFallback(br: BufferedReader) {
        while (true) {
            val raw = br.readLine() ?: break
            val line = raw.trim({ it <= ' ' })
            if (line.isEmpty()) continue

            if (line.startsWith("#")) {
                val afterHash = line.substring(1).trim({ it <= ' ' })
                // Check if this is a commented-out package line like:
                // # com.google.android.katniss  # Google Assistant (kept by user choice)
                var candidatePkg = afterHash
                var inlineComment = ""
                val hashIdx = afterHash.indexOf('#')
                if (hashIdx >= 0) {
                    candidatePkg = afterHash.substring(0, hashIdx).trim({ it <= ' ' })
                    inlineComment = afterHash.substring(hashIdx + 1).trim({ it <= ' ' })
                }
                if (looksLikePackageName(candidatePkg)) {
                    val desc = if (!inlineComment.isEmpty()) inlineComment else currentSection
                    optionalPkgComments.put(candidatePkg, desc)
                } else if ((
                    !afterHash.startsWith("Disabled ") &&
                        !afterHash.startsWith("Already ") &&
                        !afterHash.startsWith("System ") &&
                        !afterHash.startsWith("Android ") &&
                        !afterHash.startsWith("Restore:") &&
                        !afterHash.startsWith("while ") &&
                        !afterHash.contains("pm enable")
                    )
                ) {
                    currentSection = afterHash
                }
                continue
            }

            var pkg = line
            var inlineComment = ""
            val hashIdx = line.indexOf('#')
            if (hashIdx >= 0) {
                pkg = line.substring(0, hashIdx).trim({ it <= ' ' })
                inlineComment = line.substring(hashIdx + 1).trim({ it <= ' ' })
            }
            if (looksLikePackageName(pkg)) {
                val desc = if (!inlineComment.isEmpty()) inlineComment else currentSection
                activePkgComments.put(pkg, desc)
            }
        }
    }

    companion object {
        private const val HEADING: Int = 1
        private const val ACTIVE: Int = 2
        private fun looksLikePackageName(s: String?): Boolean {
            if (s == null || s.length < 5 || s.contains(" ") || !s.contains(".")) return false
            return s.matches(("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$").toRegex())
        }
    }
}
