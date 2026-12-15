package com.psl.lab.physics

import java.io.File

/** Replay mode: sensor traces saved as CSV (t_sec,x,y,z) so experiments can be re-analysed without the phone moving. */
object TraceIO {
    fun write(file: File, samples: List<Sample>) {
        file.parentFile?.mkdirs()
        file.bufferedWriter().use { w ->
            w.write("t_sec,x,y,z\n")
            for (s in samples) w.write("${s.t},${s.x},${s.y},${s.z}\n")
        }
    }

    fun read(file: File): List<Sample> =
        file.readLines().drop(1).filter { it.isNotBlank() }.map {
            val p = it.split(',')
            Sample(p[0].toDouble(), p[1].toDouble(), p[2].toDouble(), p[3].toDouble())
        }

    fun latest(dir: File?, prefix: String): File? =
        dir?.listFiles { f -> f.name.startsWith(prefix) && f.name.endsWith(".csv") }?.maxByOrNull { it.lastModified() }
}
