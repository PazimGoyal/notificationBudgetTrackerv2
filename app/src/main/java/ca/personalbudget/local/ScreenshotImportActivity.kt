package ca.personalbudget.local

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ca.personalbudget.local.data.BudgetDatabase
import ca.personalbudget.local.data.Transaction
import ca.personalbudget.local.data.CategoryEngine
import ca.personalbudget.local.data.StatementDates
import ca.personalbudget.local.data.ScreenshotRows
import ca.personalbudget.local.data.Money
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import ca.personalbudget.local.reconcile.ImportReconciler
import ca.personalbudget.local.reconcile.IngestOutcome
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private data class OcrPage(val lines:List<ScreenshotRows.Line>,val text:String)

class ScreenshotImportActivity : ComponentActivity() {
 override fun onCreate(savedInstanceState: Bundle?) {
  super.onCreate(savedInstanceState)
  window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
  val uri=if(android.os.Build.VERSION.SDK_INT>=33)intent.getParcelableExtra(android.content.Intent.EXTRA_STREAM,Uri::class.java)
      else @Suppress("DEPRECATION") intent.getParcelableExtra<Uri>(android.content.Intent.EXTRA_STREAM)
  val pdf=intent.type=="application/pdf"||uri?.let{contentResolver.getType(it)=="application/pdf"}==true
  val prefs=getSharedPreferences("wealth_settings",MODE_PRIVATE)
  UiPalette.select(prefs.getString("ui_theme","MINT")?:"MINT")
  UiPalette.dense=prefs.getBoolean("ui_dense",false)
  setContent { MaterialTheme(colorScheme=UiPalette.colors()){ImportScreen(uri,pdf)} }
 }

 @OptIn(ExperimentalMaterial3Api::class)
 @Composable private fun ImportScreen(uri:Uri?,pdf:Boolean) {
  val db=remember{BudgetDatabase.get(this)}
  val dao=db.transactions()
  val accounts by dao.observeAccounts().collectAsState(initial=emptyList())
  val scope=rememberCoroutineScope()
  var accountId by remember{mutableStateOf("")}
  val account=accounts.firstOrNull{it.id==accountId&&!it.archived}
  val accountType=if(account?.type=="CREDIT_CARD")"CREDIT_CARD" else "CHEQUING"
  var showAccounts by remember{mutableStateOf(false)}
  var showOptions by remember{mutableStateOf(false)}
  var showRaw by remember{mutableStateOf(false)}
  var rawEdit by remember{mutableStateOf("")}
  var dateOrder by remember{mutableStateOf("AUTO")}
  var yearText by remember{mutableStateOf(Calendar.getInstance().get(Calendar.YEAR).toString())}
  var pages by remember{mutableStateOf<List<OcrPage>>(emptyList())}
  var ocrText by remember{mutableStateOf("")}
  var parsed by remember{mutableStateOf<List<ScreenshotRows.Row>>(emptyList())}
  var selectedRows by remember{mutableStateOf(setOf<Int>())}
  var editedIndex by remember{mutableStateOf<Int?>(null)}
  var status by remember{mutableStateOf("Reading image…")}
  var reading by remember{mutableStateOf(true)}
  var importing by remember{mutableStateOf(false)}
  var completed by remember{mutableStateOf(false)}
  LaunchedEffect(uri){
   reading=true
   try{
    if(uri==null){status="No image or document was shared.";return@LaunchedEffect}
    pages=readOcr(uri,pdf)
    ocrText=pages.joinToString("\n\n"){it.text}
    if(pages.isEmpty())status="No readable text found."
   }catch(e:kotlinx.coroutines.CancellationException){throw e}
   catch(e:Exception){status="Could not read document: "+(e.localizedMessage?:"Unknown error")}
   finally{reading=false}
  }
  // Changing account/date options reuses OCR coordinates, not another ML Kit scan.
  LaunchedEffect(pages,accountId,dateOrder,yearText){
   if(pages.isEmpty())return@LaunchedEffect
   val year=yearText.toIntOrNull()?.takeIf{it in 1900..2100}
   if(year==null){parsed=emptyList();selectedRows=emptySet();status="Enter a valid statement year.";return@LaunchedEffect}
   val order=if(dateOrder=="AUTO")ScreenshotRows.inferredOrder(pages.map{it.lines},year)?:"AUTO" else dateOrder
   parsed=withContext(Dispatchers.Default){pages.flatMapIndexed{index,page->
    ScreenshotRows.parse(page.lines,accountType,order,year,pdf).map{row->
     val mismatch=row.currency!=null&&account!=null&&!row.currency.equals(account.currency,true)
     row.copy(raw=if(pdf)"PDF page ${index+1} · "+row.raw else row.raw,
         issues=row.issues+(if(mismatch)listOf("Currency differs from selected account")else emptyList()))
    }
   }}
   selectedRows=if(pdf)emptySet()else parsed.indices.filter{parsed[it].ready}.toSet()
   status=if(parsed.isEmpty())"No matching rows. Open extracted text to correct it and parse again." else "${parsed.size} found · ${parsed.count{!it.ready}} need attention"
   completed=false
  }
  val busy=reading||importing
  Scaffold(containerColor=UiPalette.background,topBar={
   Surface(color=UiPalette.background){Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(horizontal=10.dp,vertical=4.dp),
    verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
    TextButton(onClick={finish()},enabled=!importing){Text("Close")}
    Column(Modifier.weight(1f)){Text(if(pdf)"Import statement" else "Import screenshot",fontWeight=androidx.compose.ui.text.font.FontWeight.SemiBold)
     Text(status,fontSize=11.sp,color=UiPalette.muted,maxLines=2)}
    TextButton(onClick={showOptions=true},enabled=!busy){Text("Options")}
   }}
  },bottomBar={
   Surface(color=UiPalette.panel){Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal=14.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
    Button(enabled=!busy&&!completed&&account!=null&&selectedRows.any{parsed.getOrNull(it)?.ready==true},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp),onClick={
     val target=account?:return@Button
     val rows=parsed.toList();val approved=selectedRows.toSet()
     importing=true
     scope.launch{
      try{
       val summary=withContext(Dispatchers.IO){db.withTransaction{
        val actual=requireNotNull(dao.accountById(target.id)){"Account no longer exists."}
        require(!actual.archived&&actual.currency==target.currency&&actual.type==target.type){"Account changed. Select it again."}
        val rules=dao.getMerchantRules();val batchIds=mutableListOf<Long>();val occurrences=mutableMapOf<String,Int>()
        var added=0;var matched=0;var replayed=0;var duplicates=0
        val createdIds=mutableListOf<Long>()
        rows.forEachIndexed{index,row->
         val date=row.date?:return@forEachIndexed
         if(row.amountMinor<=0)return@forEachIndexed
         val merchant=CategoryEngine.cleanMerchant(row.description)
         val kind=when(row.kind){
          "Transfer"->"TRANSFER";"Card payment"->"CARD_PAYMENT";"Refund"->"REFUND";"Fee"->"FEE"
          else->if(row.direction=="INFLOW")"INCOME" else "PURCHASE"
         }
         val category=when(kind){"TRANSFER","CARD_PAYMENT"->"Transfers";"INCOME"->"Income";else->CategoryEngine.categorize(merchant,rules)}
         val tx=Transaction(sourceAccount=actual.name,accountId=actual.id,merchant=merchant,amountMinor=row.amountMinor,currency=actual.currency,
          occurredAt=date,rawText=row.raw,status="REVIEW",kind=kind,category=category,externalFingerprint="",userConfirmed=false,direction=row.direction)
         val identity=ImportReconciler.rowIdentity(tx);val ordinal=(occurrences[identity]?:0)+1;occurrences[identity]=ordinal
         if(index !in approved||!row.ready)return@forEachIndexed
         require(row.currency==null||row.currency.equals(actual.currency,true)){"Review currency before importing."}
         val key=(if(pdf)"pdf:" else "screenshot:")+ImportReconciler.hash(identity+"|"+ordinal)
         val legacy=ImportReconciler.hash(actual.name.lowercase(Locale.ROOT)+"|"+date+"|"+row.description.lowercase(Locale.ROOT)+"|"+row.amountMinor)
         val outcome=dao.ingest(if(ordinal>1)tx.copy(status="DUPLICATE_REVIEW")else tx,key,if(pdf)"PDF" else "SCREENSHOT",batchIds,if(!pdf&&ordinal==1)legacy else null)
         outcome.id?.let{batchIds.add(it)}
         when(outcome.outcome){IngestOutcome.INSERTED->{added++;outcome.id?.let{createdIds.add(it)}};IngestOutcome.MATCHED->matched++;IngestOutcome.REPLAY->replayed++;IngestOutcome.DUPLICATE_REVIEW->{duplicates++;outcome.id?.let{createdIds.add(it)}}}
        }
        dao.reconcileAutomaticDuplicates()
        val surviving=createdIds.mapNotNull{dao.transactionById(it)}
        matched+=createdIds.size-surviving.size
        duplicates=surviving.count{it.status=="DUPLICATE_REVIEW"}
        added=surviving.size-duplicates
        val linked=ca.personalbudget.local.reconcile.TransactionMatcher.linkUnambiguous(dao)
        "Added $added · merged $matched · already captured $replayed · possible duplicates $duplicates · linked $linked"
       }}
       status=summary;completed=true;selectedRows=emptySet()
      }catch(e:kotlinx.coroutines.CancellationException){throw e}
      catch(e:Exception){status="Import rolled back: "+(e.message?:"Unknown error")}
      finally{importing=false}
     }
    }){Text(if(importing)"Importing…" else if(completed)"Import completed" else "Import ${selectedRows.size} selected")}
    if(completed)TextButton(onClick={setResult(Activity.RESULT_OK);finish()},modifier=Modifier.fillMaxWidth()){Text("Done")}
   }}
  }){padding->
   Column(Modifier.fillMaxSize().padding(padding).padding(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
    Surface(onClick={showAccounts=true},enabled=!busy,color=UiPalette.panel,shape=androidx.compose.foundation.shape.RoundedCornerShape(12.dp),modifier=Modifier.fillMaxWidth()){
     Row(Modifier.fillMaxWidth().padding(10.dp),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
      Column(Modifier.weight(1f)){Text(account?.name?:"Select destination account",fontWeight=androidx.compose.ui.text.font.FontWeight.Medium);Text(account?.let{it.type.replace('_',' ')+" · "+it.currency}?:"Choose an existing portfolio account",fontSize=11.sp,color=UiPalette.muted)}
      Text("Change",color=UiPalette.accent,fontSize=12.sp)
     }
    }
    if(reading)LinearProgressIndicator(Modifier.fillMaxWidth())
    if(!busy&&!completed&&parsed.isNotEmpty())Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
     Text("${selectedRows.size} selected · ${parsed.count{!it.ready}} need attention",Modifier.weight(1f),fontSize=11.sp,color=UiPalette.muted)
     if(!pdf)TextButton(onClick={selectedRows=parsed.indices.filter{parsed[it].ready}.toSet()}){Text("Select valid")}
     TextButton(onClick={selectedRows=emptySet()}){Text("Clear")}
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(if(UiPalette.dense)4.dp else 7.dp)){
     itemsIndexed(parsed,key={i,_->i}){index,row->
      val date=row.date?.let{StatementDates.localDay(it).toString()}?:"Date needs review"
      Surface(color=UiPalette.panel,shape=androidx.compose.foundation.shape.RoundedCornerShape(12.dp),modifier=Modifier.fillMaxWidth()){
       Row(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=if(UiPalette.dense)3.dp else 7.dp),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
        Checkbox(checked=index in selectedRows,enabled=!busy&&!completed&&row.ready,onCheckedChange={checked->selectedRows=if(checked)selectedRows+index else selectedRows-index})
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
         Text(row.description,fontSize=13.sp,fontWeight=androidx.compose.ui.text.font.FontWeight.Medium)
         Text("$date · ${row.kind} · ${row.direction.lowercase(Locale.ROOT)}",fontSize=10.sp,color=UiPalette.muted)
         if(row.issues.isNotEmpty())Text(row.issues.joinToString(" · "),color=UiPalette.warning,fontSize=10.sp)
        }
        Column(horizontalAlignment=androidx.compose.ui.Alignment.End){
         Text((if(row.direction=="INFLOW")"+" else "−")+moneyForCurrency(row.amountMinor,row.currency?:account?.currency?:"CAD"),fontSize=14.sp,color=if(row.direction=="INFLOW")UiPalette.accent else UiPalette.text,fontFamily=androidx.compose.ui.text.font.FontFamily.Monospace)
         TextButton(enabled=!busy&&!completed,onClick={editedIndex=index},contentPadding=PaddingValues(horizontal=7.dp,vertical=0.dp),modifier=Modifier.heightIn(min=32.dp)){Text(if(row.ready)"Edit" else "Review",fontSize=12.sp)}
        }
       }
      }
     }
     if(!reading&&parsed.isEmpty())item{Text("No rows found. Use Options → Extracted text to correct OCR and reparse.",color=UiPalette.muted)}
    }
   }
  }
  if(showAccounts)AlertDialog(onDismissRequest={showAccounts=false},title={Text("Select import account")},text={
   Column(Modifier.heightIn(max=460.dp)){
    Text("Only existing active accounts can receive imported records.",fontSize=12.sp,color=UiPalette.muted)
    LazyColumn{itemsIndexed(accounts.filterNot{it.archived}){_,a->
     TextButton(modifier=Modifier.fillMaxWidth(),onClick={accountId=a.id;showAccounts=false}){
      Column(Modifier.weight(1f)){Text(a.name);Text(a.type+" · "+a.currency,fontSize=11.sp,color=UiPalette.muted)}
     }
    }}
   }
  },confirmButton={TextButton(onClick={showAccounts=false}){Text("Cancel")}})
  if(showOptions)AlertDialog(onDismissRequest={showOptions=false},title={Text("Reading options")},text={
   Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
    Field("Year for dates without a year",yearText){yearText=it.filter(Char::isDigit).take(4)}
    Choice("Numeric date order",dateOrder,listOf("AUTO" to "Auto (ambiguous dates need review)","DD/MM/YYYY" to "Day / Month / Year","MM/DD/YYYY" to "Month / Day / Year")){dateOrder=it}
    Text("The selected account determines credit-card or bank-account direction. Running balance candidates must be checked.",fontSize=12.sp,color=UiPalette.muted)
    TextButton(onClick={rawEdit=ocrText;showOptions=false;showRaw=true}){Text("Extracted text · correct and reparse")}
   }
  },confirmButton={TextButton(onClick={showOptions=false}){Text("Done")}})
  if(showRaw)FinanceDialog("Extracted text",{showRaw=false},{
   ocrText=rawEdit;pages=listOf(OcrPage(ScreenshotRows.plainLines(rawEdit),rawEdit));showRaw=false
  },rawEdit.isNotBlank()){
   OutlinedTextField(rawEdit,{rawEdit=it},modifier=Modifier.fillMaxWidth().heightIn(min=180.dp,max=350.dp),label={Text("OCR text")})
   Text("Editing the text discards the original visual column positions; check every candidate.",fontSize=11.sp,color=UiPalette.warning)
  }
  editedIndex?.let{index->parsed.getOrNull(index)?.let{row->
   var name by remember(index){mutableStateOf(row.description)}
   var amount by remember(index){mutableStateOf(java.math.BigDecimal.valueOf(row.amountMinor,2).toPlainString())}
   var date by remember(index){mutableStateOf(row.date?.let{StatementDates.localDay(it).toString()}?:"")}
   var direction by remember(index){mutableStateOf(row.direction)}
   var kind by remember(index){mutableStateOf(row.kind)}
   val minor=Money.parse(amount)?.takeIf{it>0}
   val at=StatementDates.parse(date,"YYYY-MM-DD")?.let{StatementDates.localDay(it).atTime(12,0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()}
   FinanceDialog("Verify transaction",{editedIndex=null},{
    val updated=row.copy(description=name.trim(),date=at,amountMinor=requireNotNull(minor),direction=direction,kind=kind,issues=emptyList(),currency=account?.currency?:row.currency)
    parsed=parsed.mapIndexed{i,r->if(i==index)updated else r};selectedRows=selectedRows+index;editedIndex=null
   },name.isNotBlank()&&minor!=null&&at!=null&&account!=null&&
       (kind !in setOf("Deposit","Refund")||direction=="INFLOW")&&(kind !in setOf("Withdrawal","Card purchase","Fee")||direction=="OUTFLOW")){
    if(row.issues.isNotEmpty())Text(row.issues.joinToString("\n"),color=UiPalette.warning,fontSize=12.sp)
    Field("Merchant",name){name=it}
    Field("Date (YYYY-MM-DD)",date){date=it}
    if(row.amountOptions.size>1)Choice("Detected amounts",Money.parse(amount)?.toString().orEmpty(),row.amountOptions.map{it.toString() to moneyForCurrency(it,account?.currency?:"CAD")}){v->amount=java.math.BigDecimal.valueOf(v.toLong(),2).toPlainString()}
    Field("Amount",amount){amount=it}
    Choice("Direction",direction,listOf("OUTFLOW" to "Money out","INFLOW" to "Money in")){direction=it}
    Choice("Type",kind,listOf("Withdrawal","Deposit","Card purchase","Card payment","Transfer","Refund","Fee").map{it to it}){kind=it}
    Text("Account: "+(account?.name?:"Select an account first")+" · "+(account?.currency?:""),fontSize=12.sp)
    Text(row.raw.take(500),fontSize=11.sp,color=UiPalette.muted)
   }
  }}
 }

 private suspend fun readOcr(uri:Uri,pdf:Boolean):List<OcrPage> = withContext(Dispatchers.IO) {
  val recognizer=TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
  suspend fun recognize(image:InputImage):Text=suspendCancellableCoroutine { continuation ->
   recognizer.process(image).addOnSuccessListener{if(continuation.isActive)continuation.resume(it)}
    .addOnFailureListener{if(continuation.isActive)continuation.resumeWithException(it)}
  }
  try {
   fun toPage(result:Text,offset:Int=0,sample:Int=1):OcrPage{
    val lines=result.textBlocks.flatMap{it.lines}.mapNotNull{line->line.boundingBox?.let{b->
      ScreenshotRows.Line(line.text,offset+b.top*sample,b.left*sample,b.right*sample,offset+b.bottom*sample)
    }}
    return OcrPage(lines,result.text)
   }
   if(!pdf){
    val bounds=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
    contentResolver.openInputStream(uri)?.use{android.graphics.BitmapFactory.decodeStream(it,null,bounds)}
    if(bounds.outHeight<=2800||bounds.outWidth<=0)listOf(toPage(recognize(InputImage.fromFilePath(this@ScreenshotImportActivity,uri))))
    else {
     require(bounds.outHeight<=60000&&bounds.outWidth<=6000){"Image is too large. Split the screenshot into sections."}
     val lines=mutableListOf<ScreenshotRows.Line>()
     contentResolver.openInputStream(uri)?.use{stream->
      val decoder=android.graphics.BitmapRegionDecoder.newInstance(stream,false)?:error("Cannot decode long screenshot.")
      try {
       var sample=1;while(bounds.outWidth/sample>1800)sample*=2
       val tile=1800*sample;val overlap=180*sample
       var top=0
       while(top<decoder.height){
        val bottom=minOf(decoder.height,top+tile)
        val bitmap=decoder.decodeRegion(android.graphics.Rect(0,top,decoder.width,bottom),android.graphics.BitmapFactory.Options().apply{inSampleSize=sample})
            ?:error("Failed to read screenshot section.")
        try{
         val result=withContext(kotlinx.coroutines.NonCancellable){recognize(InputImage.fromBitmap(bitmap,0))}
         val ownedTop=if(top==0)0 else top+overlap/2
         val ownedBottom=if(bottom==decoder.height)bottom else bottom-overlap/2
         lines+=toPage(result,top,sample).lines.filter{line->(line.top+line.bottom)/2 in ownedTop until ownedBottom}
        }finally{bitmap.recycle()}
        if(bottom==decoder.height)break
        top=bottom-overlap
       }
      }finally{decoder.recycle()}
     }?:error("Cannot open image.")
     val ordered=lines.sortedWith(compareBy<ScreenshotRows.Line>{it.top}.thenBy{it.left})
     listOf(OcrPage(ordered,ordered.joinToString("\n"){it.text}))
    }
   }
   else {
    // SAF content may be streamed; make a bounded seekable app-cache copy for PdfRenderer.
    val file=java.io.File.createTempFile("statement-",".pdf",cacheDir)
    try {
     contentResolver.openInputStream(uri)?.use{ input -> file.outputStream().use{out->
      val buffer=ByteArray(65536); var size=0L
      while(true){val count=input.read(buffer);if(count<0)break;size+=count;require(size<=25_000_000L){"PDF exceeds 25 MB. Split it into smaller statements."};out.write(buffer,0,count)}
     }}?:error("Cannot open PDF.")
     PdfRenderer(android.os.ParcelFileDescriptor.open(file,android.os.ParcelFileDescriptor.MODE_READ_ONLY)).use { renderer ->
      require(renderer.pageCount in 1..30){"Use a PDF of at most 30 pages."}
      val results=mutableListOf<OcrPage>()
      for(i in 0 until renderer.pageCount)renderer.openPage(i).use { page ->
       val scale=1800.0/maxOf(page.width,page.height)
       val bitmap=Bitmap.createBitmap((page.width*scale).toInt().coerceAtLeast(1),(page.height*scale).toInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888)
       try{bitmap.eraseColor(android.graphics.Color.WHITE);page.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);results.add(toPage(withContext(kotlinx.coroutines.NonCancellable){recognize(InputImage.fromBitmap(bitmap,0))}))}
       finally{bitmap.recycle()}
      }
      results
     }
    }finally{file.delete()}
   }
  }finally{recognizer.close()}
 }

}
