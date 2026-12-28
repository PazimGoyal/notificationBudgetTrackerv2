package ca.personalbudget.local.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import ca.personalbudget.local.data.WidgetDashboard
import kotlinx.coroutines.launch

/** A launcher widget may be configured independently of other widgets and the in-app dashboard. */
class WidgetConfigActivity:ComponentActivity() {
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        val id=intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,AppWidgetManager.INVALID_APPWIDGET_ID)
        setResult(RESULT_CANCELED,Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,id))
        val manager=AppWidgetManager.getInstance(this)
        val provider=manager.getAppWidgetInfo(id)?.provider
        if(id==AppWidgetManager.INVALID_APPWIDGET_ID||!WidgetRefresh.owns(this,provider)){finish();return}
        setContent {
            MaterialTheme(colorScheme=darkColorScheme(primary=Color(0xFF5EEAD4),background=Color(0xFF0A0B0D),surface=Color(0xFF14161A))) {
                var selected by remember { mutableStateOf(WidgetRefresh.selected(this,id,provider)) }
                var search by remember { mutableStateOf("") }
                var saving by remember { mutableStateOf(false) }
                Surface(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.background) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                        Text("Choose widget",style=MaterialTheme.typography.headlineSmall)
                        Text("Select one of ${WidgetDashboard.options.size} dashboard views. Add another widget for a different view.",style=MaterialTheme.typography.bodySmall)
                        OutlinedTextField(search,{search=it},modifier=Modifier.fillMaxWidth(),label={Text("Search metrics and charts")},singleLine=true)
                        LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)){
                            items(WidgetDashboard.options.filter{it.title.contains(search,true)||it.subtitle.contains(search,true)},key={it.id}){option->
                                Surface(shape=MaterialTheme.shapes.medium,color=MaterialTheme.colorScheme.surface){
                                    Row(Modifier.fillMaxWidth().clickable(enabled=!saving){selected=option.id}.padding(8.dp),verticalAlignment=Alignment.CenterVertically){
                                        RadioButton(selected=selected==option.id,onClick={selected=option.id},enabled=!saving)
                                        Column(Modifier.weight(1f)){
                                            Text(option.title,style=MaterialTheme.typography.bodyLarge)
                                            Text(option.subtitle,style=MaterialTheme.typography.bodySmall,color=Color(0xFFB0B5BA))
                                        }
                                    }
                                }
                            }
                        }
                        Text("Resize for charts and details. Widget privacy follows Settings.",style=MaterialTheme.typography.bodySmall)
                        Button(modifier=Modifier.fillMaxWidth(),enabled=!saving,onClick={
                            saving=true
                            WidgetRefresh.config(this@WidgetConfigActivity).edit().putString("card_$id",selected).apply()
                            lifecycleScope.launch {
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){WidgetRefresh.update(this@WidgetConfigActivity,manager,intArrayOf(id))}
                                setResult(RESULT_OK,Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,id));finish()
                            }
                        }){Text(if(saving)"Saving…" else "Save widget")}
                        TextButton(onClick={finish()},enabled=!saving,modifier=Modifier.fillMaxWidth()){Text("Cancel")}
                    }
                }
            }
        }
    }
}
