package ca.personalbudget.local

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ca.personalbudget.local.data.*
import java.util.UUID

/** Name changes never rewrite category labels, transactions or monthly limit IDs. */
@Composable
internal fun EditBudgetGroupsDialog(vm:BudgetViewModel,data:BudgetData,close:()->Unit){
    val defs=data.planning.groupDefinitions
    val groups=BudgetGroups.catalog(defs)
    val changes=remember{mutableStateMapOf<String,String>()}
    var newName by remember{mutableStateOf("")}
    val removed=remember{mutableStateMapOf<String,Boolean>()}
    val candidate=groups.filterNot{removed[it.name]==true}.mapNotNull{g->
        val label=changes[g.name]?.trim()?:g.label
        if(BudgetGroups.isCustomId(g.name)||BudgetGroup.entries.firstOrNull{it.name==g.name}?.label!=label)
            BudgetGroupDefinition(g.name,label) else null
    }
    val newId=remember{"CUSTOM_"+UUID.randomUUID().toString().replace("-","")}
    val finalDefs=if(newName.isNotBlank())candidate+BudgetGroupDefinition(newId,newName.trim()) else candidate
    val valid=BudgetGroups.validDefinitions(finalDefs)&&groups.filterNot{removed[it.name]==true}.all{(changes[it.name]?:it.label).trim().isNotEmpty()}
    FinanceDialog("Edit category groups",close,{
        vm.savePlanning{
            val current=vm.planningDao.allGroupDefinitions()
            require(current.toSet()==defs.toSet()){"Groups changed; reopen the editor."}
            require(BudgetGroups.validDefinitions(finalDefs)){"Use valid, unique group names."}
            // Only empty custom groups can be removed. Never silently discard
            // historical limits or change how existing categories are assigned.
            val categories=vm.dao.allCategories()
            val limits=vm.planningDao.allGroupLimits()
            removed.filterValues{it}.keys.forEach{id->
                require(BudgetGroups.isCustomId(id)&&categories.none{it.budgetGroup==id}&&limits.none{it.groupId==id}){
                    "Move the categories and clear all limits before removing a group."
                }
            }
            vm.planningDao.clearGroupDefinitions()
            vm.planningDao.restoreGroupDefinitions(finalDefs)
        };close()
    },valid&&(changes.isNotEmpty()||newName.isNotBlank()||removed.values.any{it})){
        Text("Rename groups, create your own, or remove an empty custom group. Existing budgets and transaction categories are preserved.",fontSize=12.sp,color=UiPalette.muted)
        groups.forEach{g->
            val deleting=removed[g.name]==true
            val members=data.categories.count{BudgetGroups.expenseCategory(it.name)&&BudgetGroups.groupOf(it.name,data.categories,defs).name==g.name}
            val limits=data.planning.groupLimits.count{it.groupId==g.name}
            val canRemove=BudgetGroups.isCustomId(g.name)&&members==0&&limits==0
            if(deleting){
                Text(g.label+" · will be removed",color=UiPalette.warning,fontSize=12.sp)
                TextButton(onClick={removed.remove(g.name)}){Text("Undo remove")}
            }else{
                OutlinedTextField(changes[g.name]?:g.label,{changes[g.name]=it},label={Text("$members categories · $limits saved limits")},
                    modifier=Modifier.fillMaxWidth(),singleLine=true,isError=(changes[g.name]?:g.label).isBlank())
                if(canRemove)TextButton(onClick={removed[g.name]=true}){Text("Remove empty group",color=UiPalette.danger,fontSize=11.sp)}
            }
        }
        HorizontalDivider()
        Text("Create a new group",fontWeight=FontWeight.SemiBold)
        Field("Group name",newName){newName=it}
        if(!valid)Text("Use unique, non-empty group names of up to 80 characters.",color=UiPalette.warning,fontSize=11.sp)
        Text("After saving, use Add / manage categories to move categories into it.",color=UiPalette.muted,fontSize=11.sp)
    }
}
