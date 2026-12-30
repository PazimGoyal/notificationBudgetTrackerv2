package ca.personalbudget.local

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Central palette and explicit on-screen privacy curtain. Device settings remain local. */
internal object UiPalette {
    val choices=listOf("MINT" to "Mint dark","BLUE" to "Ocean blue","PURPLE" to "Violet","GOLD" to "Warm gold","AMOLED" to "AMOLED black","LIGHT" to "Light")
    var theme by mutableStateOf("MINT")
        private set
    var privateView by mutableStateOf(false)
    var dense by mutableStateOf(false)
    fun space(normal:Int,compact:Int)=(if(dense)compact else normal).dp
    fun select(value:String){theme=value.takeIf{v->choices.any{it.first==v}}?:"MINT"}
    val light get()=theme=="LIGHT"
    val background get()=when{light->Color(0xFFF4F6F5);theme=="AMOLED"->Color.Black;else->Color(0xFF0A0B0D)}
    val panel get()=when{light->Color.White;theme=="AMOLED"->Color(0xFF101113);else->Color(0xFF14161A)}
    val raised get()=if(light)Color(0xFFE7ECEA)else Color(0xFF1B1E23)
    val inset get()=if(light)Color(0xFFF0F3F2)else Color(0xFF0E1013)
    val track get()=if(light)Color(0xFFD9E1DE)else Color(0xFF30363B)
    val text get()=if(light)Color(0xFF182320)else Color(0xFFF2F4F3)
    val secondary get()=if(light)Color(0xFF354642)else Color(0xFFC7CDCA)
    val muted get()=if(light)Color(0xFF546761)else Color(0xFF92979D)
    val accent get()=when(theme){
        "BLUE"->Color(0xFF82B8FF);"PURPLE"->Color(0xFFC4A7FF);"GOLD"->Color(0xFFFFD18A)
        "LIGHT"->Color(0xFF086D60);else->Color(0xFF5EEAD4)
    }
    val onAccent get()=if(light)Color.White else Color(0xFF0A0B0D)
    val danger get()=if(light)Color(0xFFB52549)else Color(0xFFFB7185)
    val warning get()=if(light)Color(0xFF8A5200)else Color(0xFFFFD18A)
    val outline get()=if(light)Color(0xFF243D34)else Color.White
    val selected get()=accent.copy(alpha=.15f)
    fun colors()=if(light)lightColorScheme(primary=accent,onPrimary=onAccent,secondary=accent,onSecondary=onAccent,
        background=background,onBackground=text,surface=panel,onSurface=text,surfaceVariant=raised,onSurfaceVariant=muted,error=danger,onError=Color.White)
        else darkColorScheme(primary=accent,onPrimary=onAccent,secondary=accent,onSecondary=onAccent,
            background=background,onBackground=text,surface=panel,onSurface=text,surfaceVariant=raised,onSurfaceVariant=muted,error=danger,onError=Color.Black)
}
