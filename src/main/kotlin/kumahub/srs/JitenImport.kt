package kumahub.srs

import java.io.IOException

private val DEFAULT = JitenKnown()

@Throws(IOException::class)
fun importJiten(srs: Srs, top: Int, sets: List<String>, jiten: JitenKnown = DEFAULT): JitenState {
    srs.replaceJiten(jiten.import(top, sets), top, sets)
    return srs.jitenImport()
}
