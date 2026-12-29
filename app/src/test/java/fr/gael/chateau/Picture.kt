package fr.gael.chateau

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Base64
import java.io.ByteArrayOutputStream

/** Dessine l'écran dans le journal de compilation, pour pouvoir le regarder. Données inventées seulement. */
fun picture(activity: Activity, name: String) {
    if (System.getenv("CHATEAU_IMAGES") == null) return
    val view = activity.window.decorView
    val b = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    activity.runOnUiThread { view.draw(Canvas(b)) }
    val out = ByteArrayOutputStream()
    Bitmap.createScaledBitmap(b, 540, 540 * b.height / b.width, true).compress(Bitmap.CompressFormat.JPEG, 75, out)
    // En petits morceaux : GitHub jette les lignes trop longues.
    Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP).chunked(4_000).forEachIndexed { i, part -> println("IMAGE $name $i $part") }
}
