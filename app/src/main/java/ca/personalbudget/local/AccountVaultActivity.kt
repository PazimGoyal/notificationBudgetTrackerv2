package ca.personalbudget.local

import android.app.Activity
import android.app.KeyguardManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import ca.personalbudget.local.data.AccountVault
import ca.personalbudget.local.data.BudgetDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Separate non-exported activity. The screen is always secure and decrypted fields live only in memory. */
class AccountVaultActivity : ComponentActivity() {
    private var name by mutableStateOf("Account")
    private var accountId:String?=null
    private var unlocked by mutableStateOf(false)
    private var loading by mutableStateOf(false)
    private var error by mutableStateOf<String?>(null)
    private var session by mutableIntStateOf(0)
    private val values=mutableStateMapOf<String,String>()
    private var authenticationPending by mutableStateOf(false)
    private var visible=false
    private var accountVerified by mutableStateOf(false)
    private val auth=registerForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
        authenticationPending=false
        if(result.resultCode==Activity.RESULT_OK)openVault() else {lock();error="Device authentication was cancelled."}
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        accountId=intent.getStringExtra("accountId")
        lifecycleScope.launch {
            val account=accountId?.let{BudgetDatabase.get(this@AccountVaultActivity).transactions().accountById(it)}
            if(account==null){finish();return@launch}
            name=account.name;accountVerified=true
        }
        setContent { MaterialTheme(colorScheme=darkColorScheme(primary=Color(0xFF5EEAD4),background=Color(0xFF0A0B0D),surface=Color(0xFF14161A))) { VaultScreen() } }
    }
    override fun onStart(){super.onStart();visible=true}
    override fun onStop(){visible=false;lock();super.onStop()}
    private fun lock(){unlocked=false;loading=false;values.clear();session++}
    @Suppress("DEPRECATION")
    private fun authenticate(){
        val manager=getSystemService(KeyguardManager::class.java)
        if(manager?.isDeviceSecure!=true){error="Set a secure device screen lock before creating a vault.";return}
        val intent=manager.createConfirmDeviceCredentialIntent("Unlock account vault","Authenticate with your device screen lock")
        if(intent==null){error="Device credential authentication is unavailable.";return}
        error=null;loading=true
        lifecycleScope.launch {
            val ready=runCatching{withContext(Dispatchers.IO){AccountVault.prepare()}}
            loading=false
            ready.onSuccess{if(visible){authenticationPending=true;auth.launch(intent)}}
                .onFailure{error="Unable to create or access the secure device key. Check your device screen lock."}
        }
    }
    private fun openVault(){
        val id=accountId?:return
        loading=true;error=null
        lifecycleScope.launch{
            val result=runCatching{withContext(Dispatchers.IO){AccountVault.read(this@AccountVaultActivity,id)}}
            loading=false
            result.onSuccess{data->
                // Deliver only to the visible activity; a backgrounded vault remains locked.
                if(visible){values.clear();values.putAll(data);unlocked=true;session++}
            }.onFailure{lock();error="Unable to unlock the vault. Authenticate again. If the screen lock or device changed, the key may be unavailable."}
        }
    }
    private fun saveVault(){
        val id=accountId?:return
        val snapshot=values.toMap();loading=true;error=null
        lifecycleScope.launch{
            val result=runCatching{withContext(Dispatchers.IO){AccountVault.save(this@AccountVaultActivity,id,snapshot)}}
            loading=false
            result.onSuccess{lock();error="Account details saved. Authenticate to view them again."}
                .onFailure{lock();error="Nothing was saved. Authentication expired or the device key is unavailable."}
        }
    }
    @Composable private fun VaultScreen(){
        var revealed by remember(session){mutableStateOf(false)}
        var erase by remember(session){mutableStateOf(false)}
        LaunchedEffect(unlocked,session){if(unlocked){delay(240_000);lock();error="Vault locked after four minutes."}}
        Surface(Modifier.fillMaxSize(),color=Color(0xFF0A0B0D)){
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(16.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
                TextButton(onClick={finish()}){Text("← Back")}
                Text("Account details",style=MaterialTheme.typography.headlineSmall,color=Color(0xFFF2F4F3))
                Text(name,color=Color(0xFF5EEAD4),style=MaterialTheme.typography.titleMedium)
                Text("Private device vault · encrypted with a screen-lock-protected key · excluded from normal backups.",color=Color(0xFF92979D))
                error?.let{Text(it,color=Color(0xFFFFD18A))}
                if(!unlocked){
                    Button(enabled=accountVerified&&!loading&&!authenticationPending,onClick={authenticate()},modifier=Modifier.fillMaxWidth()){Text(if(loading)"Unlocking…" else "Authenticate to open vault")}
                    Text("Vault details cannot be recovered after uninstall, device replacement or key invalidation. Prefer your password manager for bank PINs and passwords.",color=Color(0xFF92979D))
                }else{
                    Row{Checkbox(revealed,{revealed=it});Text("Reveal sensitive fields",Modifier.padding(top=12.dp))}
                    Text("The vault locks when you leave this screen or after four minutes. Save before leaving. Bank PIN/password storage is optional.",color=Color(0xFF92979D))
                    for((key,label) in AccountVault.fields){
                        val secret=key in setOf("number","client","login","password","pin","iban")
                        OutlinedTextField(value=values[key].orEmpty(),onValueChange={if(it.length<=4096)values[key]=it},
                            modifier=Modifier.fillMaxWidth(),label={Text(label)},singleLine=key!="notes"&&key!="branch",
                            keyboardOptions=KeyboardOptions(keyboardType=if(secret)KeyboardType.Password else KeyboardType.Text),
                            visualTransformation=if(secret&&!revealed)PasswordVisualTransformation()else VisualTransformation.None)
                    }
                    Button(enabled=!loading,onClick={saveVault()},modifier=Modifier.fillMaxWidth()){Text("Save & lock")}
                    OutlinedButton(enabled=!loading,onClick={lock()},modifier=Modifier.fillMaxWidth()){Text("Lock without saving")}
                    TextButton(enabled=!loading,onClick={erase=true}){Text("Delete stored account details",color=MaterialTheme.colorScheme.error)}
                }
            }
        }
        if(erase)AlertDialog(onDismissRequest={erase=false},title={Text("Delete vault details?")},text={Text("This permanently removes this account's stored details, not the account or its financial transactions.")},confirmButton={TextButton(onClick={
            AccountVault.delete(this@AccountVaultActivity,accountId.orEmpty());lock();erase=false;error="Account details deleted."
        }){Text("Delete")}},dismissButton={TextButton(onClick={erase=false}){Text("Cancel")}})
    }
}
