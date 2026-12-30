package ca.personalbudget.local

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.RateReview
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val background get() = UiPalette.background
private val panel get() = UiPalette.panel
private val accent get() = UiPalette.accent
private val foreground get() = UiPalette.text
private val secondary get() = UiPalette.secondary
internal data class ChromeAction(val label:String,val run:()->Unit)

@Composable
internal fun FinanceToolbar(
    title:String,
    subtitle:String?,
    month:String?,
    offset:Int,
    allowFuture:Boolean,
    onPrevious:()->Unit,
    onNext:()->Unit,
    onCurrent:()->Unit,
    onEdit:()->Unit,
    onBack:(()->Unit)?,
    actions:List<ChromeAction>,
    onSearch:()->Unit,onPrivacy:()->Unit,onReview:()->Unit,reviewCount:Int
) {
    var menu by remember { mutableStateOf(false) }
    Surface(color=background,modifier=Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars)) {
        Column(Modifier.padding(horizontal=14.dp,vertical=4.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                if(onBack!=null)IconButton(onClick=onBack){Icon(Icons.Filled.ArrowBack,"Back",tint=foreground)}
                Column(Modifier.weight(1f).padding(start=if(onBack==null)4.dp else 0.dp)){
                    Text(title,color=foreground,fontWeight=FontWeight.SemiBold,fontSize=23.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                    if(!subtitle.isNullOrBlank())Text(subtitle,color=secondary,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                IconButton(onClick=onSearch,modifier=Modifier.size(40.dp)){Icon(Icons.Filled.Search,"Search everything",tint=foreground)}
                if(reviewCount>0)IconButton(onClick=onReview,modifier=Modifier.size(40.dp)){
                    BadgedBox(badge={Badge(containerColor=UiPalette.warning,contentColor=UiPalette.onAccent){Text(if(reviewCount>99)"99+" else reviewCount.toString(),fontSize=8.sp)}}){Icon(Icons.Filled.RateReview,"Review inbox",tint=accent)}
                }
                IconButton(onClick=onPrivacy,modifier=Modifier.size(40.dp)){Icon(Icons.Filled.VisibilityOff,"Hide financial information",tint=foreground)}
                IconButton(onClick=onEdit,modifier=Modifier.size(40.dp)){Icon(Icons.Filled.Edit,"Customize screen",tint=accent)}
                Box{
                    IconButton(onClick={menu=true}){Icon(Icons.Filled.MoreVert,"Quick actions",tint=foreground)}
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                        actions.forEach{action->
                            DropdownMenuItem(text={Text(action.label)},onClick={menu=false;action.run()})
                        }
                    }
                }
            }
            if(month!=null){
                Surface(color=panel,shape=RoundedCornerShape(14.dp),border=BorderStroke(1.dp,UiPalette.outline.copy(alpha=.08f))){
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        IconButton(onClick=onPrevious){Icon(Icons.Filled.ChevronLeft,"Previous month",tint=foreground)}
                        Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally){
                            Text(month,color=foreground,fontSize=14.sp,fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
                            if(offset!=0)TextButton(onClick=onCurrent,contentPadding=PaddingValues(horizontal=6.dp,vertical=0.dp),modifier=Modifier.heightIn(min=32.dp)){Text("Current month",fontSize=11.sp)}
                        }
                        IconButton(onClick=onNext,enabled=allowFuture||offset<0){Icon(Icons.Filled.ChevronRight,"Next month",tint=if(allowFuture||offset<0)foreground else secondary.copy(alpha=.45f))}
                    }
                }
            }
        }
    }
}

@Composable
internal fun RowScope.FinanceDockItem(label:String,selected:Boolean,image:ImageVector,reviewCount:Int=0,onClick:()->Unit){
    Column(
        Modifier.weight(1f).heightIn(min=52.dp).selectable(selected,onClick=onClick,role=Role.Tab).padding(vertical=4.dp),
        horizontalAlignment=Alignment.CenterHorizontally,
        verticalArrangement=Arrangement.Center
    ){
        Surface(color=if(selected)accent.copy(alpha=.13f)else Color.Transparent,shape=RoundedCornerShape(14.dp)) {
            Box(Modifier.width(40.dp).height(28.dp),contentAlignment=Alignment.Center){
                BadgedBox(badge={if(reviewCount>0)Badge(containerColor=UiPalette.warning,contentColor=background){Text(if(reviewCount>99)"99+" else reviewCount.toString(),fontSize=9.sp)}}){
                    Icon(image,label,tint=if(selected)accent else secondary,modifier=Modifier.size(21.dp))
                }
            }
        }
        Text(label,color=if(selected)accent else secondary,fontSize=10.sp,fontWeight=if(selected)FontWeight.SemiBold else FontWeight.Normal,maxLines=1)
    }
}

@Composable
internal fun RowScope.FinanceAddAction(onClick:()->Unit){
    Box(Modifier.weight(1f),contentAlignment=Alignment.Center){
        FloatingActionButton(onClick=onClick,shape=RoundedCornerShape(17.dp),containerColor=accent,contentColor=UiPalette.onAccent,modifier=Modifier.size(46.dp),elevation=FloatingActionButtonDefaults.elevation(0.dp,0.dp,0.dp,0.dp)){
            Icon(Icons.Filled.Add,"Add transaction",modifier=Modifier.size(25.dp))
        }
    }
}
