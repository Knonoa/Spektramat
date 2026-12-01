package com.spektra.latent.data

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.spektra.latent.LatentApp
import com.spektra.latent.Startup
import com.spektra.latent.model.Look
import com.spektra.latent.model.Edge
import com.spektra.latent.model.DateBack
import com.spektra.latent.model.WhitePoint
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Production-only driver: invokes the unmodified App exporter for promotional assets. */
@RunWith(AndroidJUnit4::class)
class PromoAssetsTest {
 @Test fun renderAssets() = runBlocking {
  val args=InstrumentationRegistry.getArguments()
  org.junit.Assume.assumeTrue("Promotional render requires -e promoMode render and a source photo", args.containsKey("promoMode"))
  val app=ApplicationProvider.getApplicationContext<LatentApp>()
  val ready=withTimeout(120_000){app.startup.first{it is Startup.Ready} as Startup.Ready}
  val out=File(app.getExternalFilesDir(null),"promo").apply{mkdirs()}
  val file=File(out,"harbor-original.png")
  require(file.exists()) { "Source photo must be pushed before execution" }
  val base=Look(whitePoint=WhitePoint.Expanded)
  val frame=ready.library.rolls.value.flatMap{it.frames}.firstOrNull{it.name=="harbor-original.png"}
    ?: ready.library.addCapture(File(out,"import-copy.png").also{file.copyTo(it,true)},"harbor-original.png",base,null)!!
  val mode=args.getString("promoMode") ?: "render"
  if (mode == "reel") {
   val results=JSONArray()
   val stocks=listOf("kodak_portra_400","kodak_gold_200","fujifilm_velvia_100","kodak_tri_x_400")
   val edges=listOf(
    "clean" to Edge(on=false),
    "filed" to Edge(on=true,view="filed",gate="square",holes="black"),
    "rounded" to Edge(on=true,view="strip",gate="rounded",holes="black"),
    "square" to Edge(on=true,view="strip",gate="square",holes="black"),
   )
   for (stock in stocks) for ((style,edge) in edges) {
    val look=base.withFilm(stock).copy(edge=edge)
    val name="reel-$stock-$style.jpg"
    val printed=Printer.print(app,ready.library,frame,look,0,PrintFormat.JPEG){}
    app.contentResolver.openInputStream(printed.uri)!!.use { input -> File(out,name).outputStream().use { input.copyTo(it) } }
    results.put(JSONObject().put("file",name).put("film",stock).put("name",com.spektra.latent.engine.FilmEngine.catalog.film(stock)?.name ?: stock).put("edge",style).put("width",printed.width).put("height",printed.height).put("look",look.toJson()))
    printed.shown.recycle()
    File(out,"reel-recipes.json").writeText(results.toString(2))
    println("PROMO_REEL_DONE $name")
   }
   return@runBlocking
  }
  val recipes=listOf(
   "01-portra" to base.withFilm("kodak_portra_400"),
   "02-gold" to base.withFilm("kodak_gold_200"),
   "03-velvia" to base.withFilm("fujifilm_velvia_100"),
   "04-trix" to base.withFilm("kodak_tri_x_400"),
   "05-strip" to base.withFilm("kodak_portra_400").copy(edge=Edge(on=true,view="strip",gate="rounded",holes="black")),
   "06-filed" to base.withFilm("kodak_portra_400").copy(edge=Edge(on=true,view="filed",gate="square",holes="black")),
   "07-date" to base.withFilm("kodak_portra_400").copy(edge=Edge(on=true,view="strip",gate="rounded",holes="black"),date=DateBack(on=true,corner="tr",size=150f,manual="2026-11-16")),
  )
  if(mode=="configure") {
   val key=args.getString("recipe") ?: "01-portra"
   ready.library.saveLook(frame.id,recipes.first{it.first==key}.second)
   return@runBlocking
  }
  val results=JSONArray()
  for((name,look) in recipes.filter{mode!="final" || it.first=="07-date"}) {
   println("PROMO_RENDER_START $name")
   val printed=Printer.print(app,ready.library,frame,look,0,PrintFormat.JPEG){stage->println("PROMO_STAGE $name $stage")}
   val dest=File(out,"$name.jpg")
   app.contentResolver.openInputStream(printed.uri)!!.use{input->dest.outputStream().use{input.copyTo(it)}}
   results.put(JSONObject().put("file",dest.name).put("width",printed.width).put("height",printed.height)
      .put("look",look.toJson()).put("source","Printer.print -> Decoder native original -> FilmEngine.developFloat -> JPEG"))
   printed.shown.recycle()
   File(out,"recipes.json").writeText(JSONObject().put("frameId",frame.id).put("source",file.name).put("variants",results).toString(2))
   println("PROMO_RENDER_DONE $name ${printed.width}x${printed.height}")
  }
  ready.library.saveLook(frame.id,recipes.last().second)
 }
}
