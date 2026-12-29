package ca.personalbudget.local.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import ca.personalbudget.local.reconcile.ImportReconciler
import ca.personalbudget.local.reconcile.IngestOutcome
import ca.personalbudget.local.reconcile.IngestResult
import ca.personalbudget.local.reconcile.TransactionMatcher

data class CategorySpend(val category: String, val amountMinor: Long)

@Dao
interface TransactionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveAccount(account: FinancialAccount)

    @Query("UPDATE accounts SET archived=:archived WHERE id=:id")
    suspend fun setAccountArchived(id:String,archived:Boolean)
    @Query("SELECT COUNT(*) FROM asset_holdings WHERE accountId=:id")
    suspend fun holdingCount(id:String):Int
    @androidx.room.Transaction
    suspend fun archiveAccount(id:String,archive:Boolean) {
        val account=requireNotNull(accountById(id))
        if(archive) {
            val rows=allTransactions().filter{it.accountId==id}
            require(AccountLedger.balance(account,rows)==0L && holdingCount(id)==0 && rows.all{it.status=="POSTED"}) {
                "Close the balance, resolve pending/review entries and move holdings before archiving."
            }
        }
        setAccountArchived(id,archive)
    }

    @Query("SELECT * FROM accounts ORDER BY type, name COLLATE NOCASE")
    fun observeAccounts(): Flow<List<FinancialAccount>>

    @Query("SELECT * FROM accounts ORDER BY id")
    suspend fun allAccounts(): List<FinancialAccount>


    @Query("SELECT * FROM accounts WHERE lower(name)=lower(:name) ORDER BY id LIMIT 1")
    suspend fun findAccountByName(name: String): FinancialAccount?
    @Query("UPDATE transactions SET sourceAccount=:name WHERE accountId=:id")
    suspend fun renameAccountTransactions(id: String, name: String)
    @Query("UPDATE transactions SET accountId=:accountId, sourceAccount=:accountName WHERE id=:id")
    suspend fun assignTransactionAccount(id: Long, accountId: String?, accountName: String)
    @Query("UPDATE transactions SET transferGroupId=:groupId, matchedTransactionId=:counterpartId, status='POSTED', kind=:kind, category=:category WHERE id=:id")
    suspend fun linkTransferSide(id: Long, groupId: String, counterpartId: Long, kind: String, category: String)

    @Query("SELECT * FROM transactions WHERE id=:id")
    suspend fun transactionById(id: Long): Transaction?

    @Query("SELECT * FROM transactions")
    suspend fun allTransactions(): List<Transaction>

    @Query("UPDATE transactions SET matchedTransactionId=NULL, transferGroupId=NULL, status='REVIEW', balanceTreatment='AUTO', balanceTreatmentSnapshotAt=NULL WHERE id=:id OR matchedTransactionId=:id")
    suspend fun unlinkTransfer(id: Long)

    @Query("SELECT * FROM transfer_dismissals")
    fun observeTransferDismissals(): Flow<List<TransferDismissal>>
    @Query("SELECT * FROM transfer_dismissals")
    suspend fun allTransferDismissals(): List<TransferDismissal>
    @Query("SELECT EXISTS(SELECT 1 FROM transfer_dismissals WHERE leftId=:left AND rightId=:right)")
    suspend fun isTransferDismissed(left: Long, right: Long): Boolean
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun saveTransferDismissal(row: TransferDismissal)
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun restoreTransferDismissals(rows: List<TransferDismissal>)
    @Query("DELETE FROM transfer_dismissals WHERE leftId=:left AND rightId=:right")
    suspend fun deleteTransferDismissal(left: Long, right: Long)
    @Query("DELETE FROM transfer_dismissals WHERE leftId IN (:ids) OR rightId IN (:ids)")
    suspend fun deleteTransferDismissalsFor(ids: List<Long>)
    @Query("DELETE FROM transfer_dismissals")
    suspend fun clearTransferDismissals()

    @androidx.room.Transaction
    suspend fun dismissTransferPair(left: Long, right: Long) {
        val a = transactionById(left) ?: return
        val b = transactionById(right) ?: return
        require(TransactionMatcher.canLink(a, b)) { "This pair is no longer eligible." }
        saveTransferDismissal(TransferDismissal.of(left, right))
    }

    @androidx.room.Transaction
    suspend fun unlinkAndDismiss(id: Long) {
        val row = transactionById(id) ?: return
        val other = row.matchedTransactionId?.let { transactionById(it) }
        require(other != null && row.transferGroupId != null && other.matchedTransactionId == id &&
            other.transferGroupId == row.transferGroupId) { "No valid linked counterpart found." }
        saveTransferDismissal(TransferDismissal.of(id, other.id))
        unlinkTransfer(id)
    }

    @Query("UPDATE transactions SET linkIgnored=1, status='POSTED', kind=:kind, category=:category, userConfirmed=1 WHERE id=:id")
    suspend fun postStandalone(id: Long, kind: String, category: String)
    @Query("UPDATE transactions SET linkIgnored=1 WHERE id=:id")
    suspend fun markLinkIgnored(id: Long)
    @Query("UPDATE transactions SET linkIgnored=0 WHERE id=:id")
    suspend fun allowTransferMatching(id: Long)

    @androidx.room.Transaction
    suspend fun confirmNoLink(id: Long, kind: String) {
        val row = requireNotNull(transactionById(id)) { "Transaction no longer exists." }
        require(row.transferGroupId == null && row.matchedTransactionId == null) { "Unlink the pair first." }
        require(row.status !in setOf("DUPLICATE_REVIEW", "PENDING") && row.kind != "HOLD") { "Resolve the pending or duplicate record first." }
        require(kind in setOf("PURCHASE","INCOME","REFUND","FEE","TRANSFER","CARD_PAYMENT")) { "Choose how this transaction should be counted." }
        require((kind !in setOf("INCOME","REFUND") || row.direction == "INFLOW") &&
            (kind !in setOf("PURCHASE","FEE") || row.direction == "OUTFLOW")) { "Choose a classification matching the money direction." }
        val category = resolveCategory(when {
            kind == "INCOME" -> "Income"
            kind == "FEE" -> "Bank fees / interest"
            kind in setOf("TRANSFER","CARD_PAYMENT") -> "Transfers"
            row.category in setOf("Income","Transfers") -> "Other"
            else -> row.category
        })
        insertCategory(Category(category))
        postStandalone(id, kind, category)
    }

    @Query("UPDATE transactions SET balanceTreatment=:mode, balanceTreatmentSnapshotAt=:snapshotAt WHERE id=:id")
    suspend fun updateBalanceTreatment(id: Long, mode: String, snapshotAt: Long?)

    @androidx.room.Transaction
    suspend fun reconcileLinkedSide(id: Long, expectedGroupId: String, expectedSnapshotAt: Long, mode: String) {
        require(mode in setOf("AUTO","APPLY","INCLUDED")) { "Unknown balance treatment." }
        val row = requireNotNull(transactionById(id)) { "Transaction no longer exists." }
        val other = row.matchedTransactionId?.let { transactionById(it) }
        require(other != null && row.transferGroupId == expectedGroupId && other.transferGroupId == expectedGroupId &&
            other.matchedTransactionId == id && row.status == "POSTED" && other.status == "POSTED") { "The transfer link changed." }
        val account = requireNotNull(row.accountId?.let { accountById(it) }) { "Account no longer exists." }
        require(account.snapshotRecordedAt == expectedSnapshotAt) { "The saved account balance changed; review it again." }
        updateBalanceTreatment(id, mode, if (mode == "AUTO") null else account.snapshotRecordedAt)
    }

    @androidx.room.Transaction
    suspend fun linkTransferPair(leftId: Long, rightId: Long, confirmForeign: Boolean = false): Boolean {
        val left = transactionById(leftId) ?: return false
        val right = transactionById(rightId) ?: return false
        val pair = TransferDismissal.of(leftId, rightId)
        if (!(TransactionMatcher.canLink(left, right) || confirmForeign && TransactionMatcher.canLinkForeign(left,right)) || isTransferDismissed(pair.leftId, pair.rightId)) return false
        val group = java.util.UUID.randomUUID().toString()
        val leftAccount = left.accountId?.let { accountById(it) }
        val rightAccount = right.accountId?.let { accountById(it) }
        if (leftAccount == null || rightAccount == null || !leftAccount.currency.equals(left.currency, true) ||
                !rightAccount.currency.equals(right.currency, true)) return false
        val kind = if (leftAccount.type == "CREDIT_CARD" || rightAccount.type == "CREDIT_CARD" ||
            left.kind == "CARD_PAYMENT" || right.kind == "CARD_PAYMENT") "CARD_PAYMENT" else "TRANSFER"
        val category = resolveCategory("Transfers")
        insertCategory(Category(category))
        updateBalanceTreatment(leftId, "AUTO", null)
        updateBalanceTreatment(rightId, "AUTO", null)
        linkTransferSide(leftId, group, rightId, kind, category)
        linkTransferSide(rightId, group, leftId, kind, category)
        return true
    }

    @androidx.room.Transaction
    suspend fun validateExistingTransferGroups() {
        val rows = allTransactions()
        rows.filter { it.transferGroupId != null }.groupBy { it.transferGroupId }.values.forEach { group ->
            val a = group.first()
            val b = group.getOrNull(1)
            val valid = group.size == 2 && b != null && a.matchedTransactionId == b.id && b.matchedTransactionId == a.id &&
                (TransactionMatcher.canLink(a.copy(matchedTransactionId=null,transferGroupId=null),b.copy(matchedTransactionId=null,transferGroupId=null)) ||
                    (a.status=="POSTED" && b.status=="POSTED" && TransactionMatcher.canLinkForeign(a.copy(matchedTransactionId=null,transferGroupId=null),b.copy(matchedTransactionId=null,transferGroupId=null)))) &&
                a.accountId?.let { accountById(it)?.currency?.equals(a.currency,true) } == true &&
                b.accountId?.let { accountById(it)?.currency?.equals(b.currency,true) } == true
            if (!valid) group.forEach { unlinkTransfer(it.id) }
            else if (b != null && (a.kind !in setOf("TRANSFER","CARD_PAYMENT") || b.kind != a.kind || a.status != "POSTED" || b.status != "POSTED")) {
                val kind = if (a.kind == "CARD_PAYMENT" || b.kind == "CARD_PAYMENT") "CARD_PAYMENT" else "TRANSFER"
                val category = resolveCategory("Transfers")
                insertCategory(Category(category))
                linkTransferSide(a.id,a.transferGroupId!!,b.id,kind,category)
                linkTransferSide(b.id,a.transferGroupId!!,a.id,kind,category)
            }
        }
    }

    @Query("SELECT * FROM accounts WHERE id=:id")
    suspend fun accountById(id: String): FinancialAccount?

    @androidx.room.Transaction
    suspend fun createManualTransfer(first: Transaction, second: Transaction) {
        val one = ingest(first, first.externalFingerprint, "MANUAL", emptyList())
        val two = ingest(second, second.externalFingerprint, "MANUAL", emptyList())
        require(one.outcome != IngestOutcome.DUPLICATE_REVIEW && two.outcome != IngestOutcome.DUPLICATE_REVIEW &&
            one.id != null && two.id != null && linkTransferPair(one.id, two.id)) {
            "Transfer could not be safely linked. Review existing duplicate or transfer candidates first."
        }
    }
    @androidx.room.Transaction
    suspend fun createMissingCounterpart(id: Long, targetId: String) {
        val row = requireNotNull(transactionById(id)) { "Transaction no longer exists." }
        val target = requireNotNull(accountById(targetId)) { "Destination account no longer exists." }
        require(row.accountId != null && row.accountId != target.id && row.currency.equals(target.currency, true) &&
            row.kind in setOf("TRANSFER","CARD_PAYMENT") && row.status !in setOf("PENDING","DUPLICATE_REVIEW") &&
            !row.linkIgnored && row.transferGroupId == null && row.matchedTransactionId == null) { "Choose an eligible transfer and a different account with the same currency." }
        val opposite = if (row.direction == "INFLOW") "OUTFLOW" else "INFLOW"
        val possible = allTransactions().any { it.accountId == targetId && it.currency.equals(row.currency,true) &&
            it.amountMinor == row.amountMinor && it.direction == opposite && it.kind != "HOLD" &&
            it.status != "PENDING" && StatementDates.daysApart(it.occurredAt, row.occurredAt) <= 5 }
        require(!possible) { "An opposite entry already exists in that account. Use Find Transfer Matches instead of creating a duplicate." }
        val candidate = row.copy(id = 0, sourceAccount = target.name, accountId = target.id, direction = opposite,
            capturedAt = System.currentTimeMillis(), rawText = "User-created counterpart for transaction #$id",
            externalFingerprint = "manual:" + java.util.UUID.randomUUID(), userConfirmed = true, status = "REVIEW",
            matchedTransactionId = null, transferGroupId = null, linkIgnored = false, balanceTreatment = "AUTO", balanceTreatmentSnapshotAt = null)
        val inserted = ingest(candidate, candidate.externalFingerprint, "MANUAL", emptyList())
        require(inserted.outcome == IngestOutcome.INSERTED && inserted.id != null && linkTransferPair(id, inserted.id)) {
            "Could not safely create and link the other side. Review possible duplicates first."
        }
    }

    @Query("DELETE FROM asset_holdings WHERE accountId=:accountId")
    suspend fun deleteHoldingsForAccount(accountId: String)

    @Query("DELETE FROM accounts WHERE id=:id")
    suspend fun deleteAccount(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveHolding(holding: AssetHolding)

    @Query("SELECT * FROM asset_holdings ORDER BY assetType, name COLLATE NOCASE")
    fun observeHoldings(): Flow<List<AssetHolding>>

    @Query("SELECT * FROM asset_holdings ORDER BY assetType, name COLLATE NOCASE")
    suspend fun allHoldings(): List<AssetHolding>

    @Query("DELETE FROM asset_holdings WHERE id=:id")
    suspend fun deleteHolding(id: String)

    @Insert
    suspend fun insert(transaction: Transaction): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCategories(categories: List<Category>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCategory(category: Category)

    @Query("SELECT * FROM categories ORDER BY name COLLATE NOCASE")
    fun observeCategories(): Flow<List<Category>>

    @Query("SELECT * FROM categories ORDER BY name COLLATE NOCASE")
    suspend fun allCategories(): List<Category>

    @Query("UPDATE categories SET monthlyBudgetMinor = :budgetMinor WHERE name = :name")
    suspend fun updateCategoryBudget(name: String, budgetMinor: Long)

    @Query("UPDATE categories SET budgetGroup=:groupId WHERE name=:name")
    suspend fun updateCategoryGroup(name: String, groupId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveMerchantRule(rule: MerchantRule)

    @Query("SELECT * FROM merchant_rules ORDER BY LENGTH(keyword) DESC")
    suspend fun getMerchantRules(): List<MerchantRule>

    @Query("SELECT * FROM import_batches ORDER BY importedAt DESC, id DESC")
    fun observeImportBatches(): Flow<List<ImportBatch>>
    @Query("SELECT * FROM import_batches WHERE id=:id")
    suspend fun importBatch(id: Long): ImportBatch?
    @Insert
    suspend fun addImportBatch(batch: ImportBatch): Long
    @Insert
    suspend fun addImportBatchItems(items: List<ImportBatchItem>)
    @Query("SELECT * FROM import_batch_items WHERE batchId=:id")
    suspend fun importBatchItems(id: Long): List<ImportBatchItem>
    @Query("SELECT * FROM import_receipts WHERE transactionId=:id")
    suspend fun receiptsFor(id: Long): List<ImportReceipt>
    @Query("DELETE FROM import_receipts WHERE transactionId IN (:ids)")
    suspend fun removeReceiptsFor(ids: List<Long>)
    @Query("UPDATE import_batches SET undoneAt=:now WHERE id=:id AND undoneAt IS NULL")
    suspend fun markBatchUndone(id: Long, now: Long)
    @Query("DELETE FROM import_batch_items")
    suspend fun clearImportBatchItems()
    @Query("DELETE FROM import_batches")
    suspend fun clearImportBatches()

    /** No destructive undo if a row is posted, linked, changed or corroborated elsewhere. */
    @androidx.room.Transaction
    suspend fun undoCsvBatch(id: Long): Int {
        val batch = requireNotNull(importBatch(id)) { "Import history entry not found." }
        require(batch.undoneAt == null) { "This import was already undone." }
        val items = importBatchItems(id)
        require(items.size == batch.added) { "Import history is incomplete." }
        require(items.isNotEmpty() || batch.appliedSnapshotSignature != null) { "No new records or balance changes to undo." }
        for (item in items) {
            val row = transactionById(item.transactionId)
            require(row != null && !hasPlanningDetails(item.transactionId) && ImportAudit.canUndo(row, item, receiptsFor(item.transactionId))) {
                "Cannot undo safely: a transaction was edited, confirmed, linked, removed or matched by another source."
            }
        }
        if (batch.appliedSnapshotSignature != null) {
            val account = batch.accountId?.let { accountById(it) }
            require(account != null && ImportAudit.account(account) == batch.appliedSnapshotSignature) {
                "Cannot undo safely: the account balance or account details have changed."
            }
            saveAccount(account.copy(balanceMinor = requireNotNull(batch.previousBalance),
                updatedAt = requireNotNull(batch.previousAsOf), snapshotRecordedAt = requireNotNull(batch.previousRecordedAt)))
        }
        // SQLite bind limits: use small chunks, all in the same transaction.
        for (ids in items.map { it.transactionId }.chunked(400)) {
            removeReceiptsFor(ids)
            deleteTransferDismissalsFor(ids)
            removeTransactions(ids)
        }
        markBatchUndone(id, System.currentTimeMillis())
        return items.size
    }

    @Query("SELECT * FROM import_receipts WHERE sourceKey=:key")
    suspend fun receipt(key: String): ImportReceipt?
    @Query("SELECT channel FROM import_receipts WHERE transactionId=:id")
    suspend fun receiptChannels(id: Long): List<String>
    @Query("SELECT * FROM import_receipts")
    suspend fun allReceipts(): List<ImportReceipt>
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun addReceipt(receipt: ImportReceipt)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun restoreReceipts(receipts: List<ImportReceipt>)
    @Query("DELETE FROM import_receipts")
    suspend fun clearReceipts()
    @Query("UPDATE import_receipts SET transactionId=:keeper WHERE transactionId IN (:ids)")
    suspend fun reassignReceipts(ids: List<Long>, keeper: Long?)
    @Query("SELECT * FROM transactions WHERE amountMinor=:amount AND upper(currency)=upper(:currency) AND direction=:direction AND occurredAt BETWEEN :from AND :to")
    suspend fun importCandidates(amount: Long, currency: String, direction: String, from: Long, to: Long): List<Transaction>

    @androidx.room.Transaction
    suspend fun ingest(incoming: Transaction, key: String, channel: String, batchIds: List<Long>, legacyFingerprint: String? = null): IngestResult {
        receipt(key)?.let { return IngestResult(it.transactionId, IngestOutcome.REPLAY) }
        // Serialized Room transaction: receipt lookup, match and insert cannot race.
        if (legacyFingerprint != null) {
            val old = receipt("legacy:" + legacyFingerprint)
            if (old != null && (old.transactionId == null || old.transactionId !in batchIds)) {
                addReceipt(ImportReceipt(key, channel, old.transactionId))
                return IngestResult(old.transactionId, IngestOutcome.REPLAY)
            }
        }
        val window = 3L * 86400000L
        val day = StatementDates.localDay(incoming.occurredAt)
        val swapped = if (day.dayOfMonth <= 12 && day.dayOfMonth != day.monthValue)
            java.time.LocalDate.of(day.year,day.dayOfMonth,day.monthValue).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() else null
        val near = importCandidates(incoming.amountMinor, incoming.currency, incoming.direction,incoming.occurredAt-window,incoming.occurredAt+window)
        val alternate = if (swapped != null) importCandidates(incoming.amountMinor,incoming.currency,incoming.direction,swapped-window,swapped+window) else emptyList()
        val candidates = (near + alternate).distinctBy { it.id }
            .filter { it.id !in batchIds && ImportReconciler.possible(it, incoming) }
        val strong = candidates.filter { it.status != "DUPLICATE_REVIEW" && ImportReconciler.strong(it,incoming) &&
            channel !in receiptChannels(it.id) && !(it.userConfirmed && incoming.userConfirmed) }
        if (candidates.size == 1 && strong.size == 1) {
            val keeper = strong.single()
            addReceipt(ImportReceipt(key, channel, keeper.id))
            updateMergedTransactionProvenance(keeper.id, (keeper.rawText + "\n[Source: " + channel + "] " + incoming.rawText).take(16000))
            return IngestResult(keeper.id, IngestOutcome.MATCHED)
        }
        val category = resolveCategory(incoming.category)
        insertCategory(Category(category))
        val review = candidates.isNotEmpty() || incoming.status == "DUPLICATE_REVIEW"
        val id = insert(incoming.copy(externalFingerprint = key, category = category,
            status = if (review) "DUPLICATE_REVIEW" else incoming.status))
        addReceipt(ImportReceipt(key, channel, id))
        return IngestResult(id, if (review) IngestOutcome.DUPLICATE_REVIEW else IngestOutcome.INSERTED)
    }

    /** A single notification occurrence can have different representations or be
     * replayed after its default account is changed. Check both identities atomically. */
    @androidx.room.Transaction
    suspend fun ingestNotification(incoming:Transaction,key:String,alertKey:String,batchIds:List<Long>,legacyFingerprint:String?):IngestResult {
        receipt(alertKey)?.let{return IngestResult(it.transactionId,IngestOutcome.REPLAY)}
        val result=ingest(incoming,key,"NOTIFICATION",batchIds,legacyFingerprint)
        addReceipt(ImportReceipt(alertKey,"NOTIFICATION",result.id))
        return result
    }

    @Query("SELECT * FROM category_aliases")
    suspend fun allCategoryAliases(): List<CategoryAlias>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveCategoryAlias(alias: CategoryAlias)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun restoreCategoryAliases(aliases: List<CategoryAlias>)
    @Query("DELETE FROM category_aliases")
    suspend fun clearCategoryAliases()
    @Query("UPDATE category_aliases SET targetName=:target WHERE lower(targetName)=lower(:source)")
    suspend fun redirectCategoryAliases(source: String, target: String)

    suspend fun resolveCategory(name: String): String {
        val aliases = allCategoryAliases()
        var current = name
        val seen = mutableSetOf<String>()
        while (seen.add(current.lowercase(java.util.Locale.ROOT))) {
            current = aliases.firstOrNull { it.sourceName.equals(current, true) }?.targetName ?: return current
        }
        return "Other"
    }

    @androidx.room.Transaction
    suspend fun seedCategories() {
        val aliases = allCategoryAliases()
        insertCategories(CategoryEngine.defaults.filter { name -> aliases.none { it.sourceName.equals(name, true) } }.map { Category(it) })
    }

    @Query("SELECT * FROM transactions ORDER BY occurredAt DESC")
    fun observeAll(): Flow<List<Transaction>>

    @Query("SELECT COALESCE(SUM(amountMinor),0) FROM transactions WHERE status='POSTED' AND kind='PURCHASE' AND occurredAt >= :start AND occurredAt < :end")
    fun postedPurchases(start: Long, end: Long): Flow<Long>

    @androidx.room.Transaction
    suspend fun bulkUpdateSelectedFields(
        ids:List<Long>,applyCategory:Boolean,category:String,applyKind:Boolean,kind:String,applyStatus:Boolean,status:String,
        applyDirection:Boolean,direction:String,applyAccount:Boolean,accountId:String?,sourceAccount:String,applyDate:Boolean,occurredAt:Long
    ):Int {
        val selected=ids.toSet()
        val old=allTransactions().filter{it.id in selected}.associateBy{it.id}
        var updated=0
        for(batch in ids.distinct().chunked(350))updated+=bulkUpdateSelectedFieldsRaw(batch,applyCategory,category,applyKind,kind,applyStatus,status,applyDirection,direction,applyAccount,accountId,sourceAccount,applyDate,occurredAt)
        if(applyAccount||applyDirection||applyDate){
            val all=allTransactions()
            val index=all.groupBy{Triple(it.amountMinor,it.currency,it.direction)}
            for(row in all.filter{it.id in selected&&it.accountId!=null&&it.transferGroupId==null&&it.status in setOf("POSTED","REVIEW")}){
                val before=old[row.id]?:continue
                val changed=before.accountId!=row.accountId||before.direction!=row.direction||StatementDates.localDay(before.occurredAt)!=StatementDates.localDay(row.occurredAt)
                if(changed&&index[Triple(row.amountMinor,row.currency,row.direction)].orEmpty().any{it.id!=row.id&&it.status!="PENDING"&&ImportReconciler.possible(it,row)})
                    updateClassification(row.id,"DUPLICATE_REVIEW",row.kind,row.category)
            }
        }
        return updated
    }

    @Query("SELECT COALESCE(SUM(CASE WHEN kind IN ('PURCHASE','FEE') THEN amountMinor WHEN kind='REFUND' THEN -amountMinor ELSE 0 END),0) FROM transactions WHERE status='POSTED' AND occurredAt >= :start AND occurredAt < :end")
    fun monthlyBudgetSpent(start: Long, end: Long): Flow<Long>

    @Query("SELECT * FROM transactions WHERE externalFingerprint = :fingerprint LIMIT 1")
    suspend fun findFingerprint(fingerprint: String): Transaction?

    @Query("UPDATE transactions SET matchedTransactionId=:counterpartId WHERE id=:id")
    suspend fun setMatchedTransaction(id: Long, counterpartId: Long?)

    @Query("UPDATE transactions SET merchant=:merchant, userConfirmed=1 WHERE id=:id")
    suspend fun updateMerchant(id: Long, merchant: String)

    @Query("SELECT * FROM transactions WHERE status='PENDING' AND kind='HOLD' ORDER BY occurredAt DESC")
    suspend fun pendingHolds(): List<Transaction>

    @Query("UPDATE transactions SET status=:status, kind=:kind, category=:category WHERE id=:id")
    suspend fun updateClassification(id: Long, status: String, kind: String, category: String)

    @Query("UPDATE transactions SET merchant=:merchant, amountMinor=:amountMinor, kind=:kind, status=:status, category=:category, userConfirmed=1 WHERE id=:id")
    suspend fun updateTransaction(id: Long, merchant: String, amountMinor: Long, kind: String, status: String, category: String)

    @Query("UPDATE transactions SET merchant=:merchant, amountMinor=:amountMinor, kind=:kind, status=:status, category=:category, direction=:direction, occurredAt=:occurredAt, accountId=:accountId, sourceAccount=:sourceAccount, userConfirmed=1 WHERE id=:id")
    suspend fun updateTransactionFields(id: Long, merchant: String, amountMinor: Long, kind: String, status: String, category: String, direction: String, occurredAt: Long, accountId: String?, sourceAccount: String)

    @Query("UPDATE transactions SET currency=:currency WHERE id=:id")
    suspend fun updateCurrency(id: Long, currency: String)

    @Insert(onConflict=OnConflictStrategy.ABORT)
    suspend fun recordManualEdit(edit:ManualEdit)
    @Query("SELECT * FROM manual_edit_history WHERE transactionId=:id ORDER BY changedAt DESC")
    suspend fun manualEdits(id:Long):List<ManualEdit>
    @Query("SELECT * FROM manual_edit_history ORDER BY changedAt DESC")
    suspend fun allManualEdits():List<ManualEdit>
    @Insert(onConflict=OnConflictStrategy.ABORT)
    suspend fun restoreManualEdits(rows:List<ManualEdit>)
    @Query("SELECT * FROM manual_edit_history WHERE id=:id")
    suspend fun manualEdit(id:String):ManualEdit?
    @Query("UPDATE manual_edit_history SET undoneAt=:at WHERE id=:id")
    suspend fun markManualEditUndone(id:String,at:Long)
    @Query("UPDATE transactions SET userConfirmed=:confirmed WHERE id=:id")
    suspend fun restoreConfirmed(id:Long,confirmed:Boolean)
    @androidx.room.Transaction
    suspend fun undoManualEdit(id:String){
        val edit=requireNotNull(manualEdit(id)){"Edit no longer exists."}
        val latest=requireNotNull(transactionById(edit.transactionId)){"Transaction removed."}
        require(edit.undoneAt==null&&latest.transferGroupId==null&&latest.matchedTransactionId==null&&ImportAudit.transaction(latest)==edit.afterSignature){"Cannot undo: transaction changed or was linked after this edit."}
        require(edit.oldAccountId==null||accountById(edit.oldAccountId)?.currency==edit.oldCurrency){"Previous account is unavailable."}
        require(findCategory(edit.oldCategory)!=null){"Previous category no longer exists."}
        updateTransactionFields(latest.id,edit.oldMerchant,edit.oldAmount,edit.oldKind,edit.oldStatus,edit.oldCategory,edit.oldDirection,edit.oldDate,edit.oldAccountId,edit.oldSource)
        updateCurrency(latest.id,edit.oldCurrency);restoreConfirmed(latest.id,edit.oldConfirmed)
        markManualEditUndone(id,System.currentTimeMillis())
    }

    @androidx.room.Transaction
    suspend fun updateTransactionDetails(id: Long, merchant: String, amountMinor: Long, kind: String, status: String, category: String, direction: String, occurredAt: Long, accountId: String?, sourceAccount: String, targetAccountId: String? = null) {
        val old = transactionById(id) ?: return
        require(old.status != "DUPLICATE_REVIEW" || status != "POSTED") { "Resolve this possible duplicate first." }
        val changed = old.amountMinor != amountMinor || old.kind != kind || old.direction != direction ||
            old.occurredAt != occurredAt || old.accountId != accountId || old.status != status
        require(old.transferGroupId == null || !changed) { "Unlink this transfer before changing its amount, direction, date, account, type or status." }
        val targetCurrency=accountId?.let{accountById(it)?.currency}?:old.currency
        val candidate=old.copy(merchant=merchant,amountMinor=amountMinor,kind=kind,status=status,category=category,direction=direction,
            occurredAt=occurredAt,accountId=accountId,sourceAccount=sourceAccount,currency=targetCurrency)
        val identityChanged=old.accountId!=accountId||old.amountMinor!=amountMinor||
            StatementDates.localDay(old.occurredAt)!=StatementDates.localDay(occurredAt)||old.direction!=direction
        val checkDuplicate=accountId!=null&&status in setOf("POSTED","REVIEW")&&old.transferGroupId==null&&identityChanged
        val duplicate=checkDuplicate&&allTransactions().any{it.id!=id&&it.status!="PENDING"&&ImportReconciler.possible(it,candidate)}
        require(!duplicate||targetAccountId==null){"A possible duplicate exists; resolve it before creating a counterpart."}
        updateTransactionFields(id, merchant, amountMinor, kind, if (duplicate) "DUPLICATE_REVIEW" else status,
            category, direction, occurredAt, accountId, sourceAccount)
        if (accountId != old.accountId) accountId?.let { accountById(it) }?.let { updateCurrency(id, it.currency) }
        if (targetAccountId != null) createMissingCounterpart(id, targetAccountId)
        val after=transactionById(id)
        if(after!=null&&after!=old&&old.transferGroupId==null&&old.matchedTransactionId==null&&after.transferGroupId==null&&after.matchedTransactionId==null) {
            recordManualEdit(ManualEdit(java.util.UUID.randomUUID().toString(),old.id,System.currentTimeMillis(),old.merchant,old.category,
                old.amountMinor,old.currency,old.kind,old.status,old.direction,old.occurredAt,old.accountId,old.sourceAccount,old.userConfirmed,ImportAudit.transaction(after),null))
        }
    }

    @Query("UPDATE transactions SET category=:category, kind=:kind, status=:status, userConfirmed=1 WHERE id IN (:ids)")
    suspend fun updateCategoryAndKindForIds(ids: List<Long>, category: String, kind: String, status: String): Int

    @Query("UPDATE transactions SET category=:category, kind=:kind, status=:status, direction=CASE WHEN :direction IS NULL THEN direction ELSE :direction END, accountId=CASE WHEN :applyAccount=1 THEN :accountId ELSE accountId END, sourceAccount=CASE WHEN :applyAccount=1 THEN :sourceAccount ELSE sourceAccount END, userConfirmed=1 WHERE id IN (:ids)")
    suspend fun bulkUpdateTransactionDetails(ids: List<Long>, category: String, kind: String, status: String, direction: String?, applyAccount: Boolean, accountId: String?, sourceAccount: String): Int

    @Query("UPDATE transactions SET category=CASE WHEN :applyCategory=1 THEN :category ELSE category END, kind=CASE WHEN :applyKind=1 THEN :kind ELSE kind END, status=CASE WHEN :applyStatus=1 THEN :status ELSE status END, direction=CASE WHEN :applyDirection=1 THEN :direction ELSE direction END, accountId=CASE WHEN :applyAccount=1 THEN :accountId ELSE accountId END, sourceAccount=CASE WHEN :applyAccount=1 THEN :sourceAccount ELSE sourceAccount END, occurredAt=CASE WHEN :applyDate=1 THEN :occurredAt ELSE occurredAt END, userConfirmed=CASE WHEN :applyStatus=1 AND :status='POSTED' THEN 1 ELSE userConfirmed END WHERE id IN (:ids) AND transferGroupId IS NULL AND (status != 'DUPLICATE_REVIEW' OR :applyStatus=0 OR :status!='POSTED')")
    suspend fun bulkUpdateSelectedFieldsRaw(
        ids: List<Long>,
        applyCategory: Boolean, category: String,
        applyKind: Boolean, kind: String,
        applyStatus: Boolean, status: String,
        applyDirection: Boolean, direction: String,
        applyAccount: Boolean, accountId: String?, sourceAccount: String,
        applyDate: Boolean, occurredAt: Long
    ): Int

    @Query("SELECT COALESCE(SUM(CASE WHEN kind IN ('PURCHASE','FEE') THEN amountMinor WHEN kind='REFUND' THEN -amountMinor ELSE 0 END),0) FROM transactions WHERE status='POSTED' AND occurredAt >= :start AND occurredAt < :end")
    suspend fun widgetSpent(start: Long, end: Long): Long

    @Query("SELECT COALESCE(SUM(amountMinor),0) FROM transactions WHERE status='POSTED' AND kind='INCOME' AND occurredAt >= :start AND occurredAt < :end")
    suspend fun widgetIncome(start: Long, end: Long): Long

    @Query("SELECT COUNT(*) FROM transactions WHERE status='POSTED' AND occurredAt >= :start AND occurredAt < :end")
    suspend fun widgetTransactionCount(start: Long, end: Long): Int

    @Query("SELECT category, SUM(CASE WHEN kind IN ('PURCHASE','FEE') THEN amountMinor WHEN kind='REFUND' THEN -amountMinor ELSE 0 END) AS amountMinor FROM transactions WHERE status='POSTED' AND occurredAt >= :start AND occurredAt < :end AND kind IN ('PURCHASE','FEE','REFUND') GROUP BY category ORDER BY amountMinor DESC LIMIT 3")
    suspend fun widgetTopCategories(start: Long, end: Long): List<CategorySpend>

    @Query("UPDATE transactions SET rawText=:rawText WHERE id=:id")
    suspend fun updateMergedTransactionProvenance(id: Long, rawText: String)

    @Query("DELETE FROM transactions WHERE id IN (:ids)")
    suspend fun removeTransactions(ids: List<Long>)

    /** Keep the snapshot's dates intact: changing them would invalidate unrelated reconciliation overrides. */
    @Query("UPDATE accounts SET balanceMinor=:balance WHERE id=:id")
    suspend fun correctSavedBalance(id:String,balance:Long):Int

    @androidx.room.Transaction
    suspend fun deleteTransactions(ids: List<Long>, reverseCovered:Boolean=true, includeLinked:Boolean=false,
                                   expectedPlan:TransactionDeletion.Plan?=null):Int {
        // Recompute inside the same Room transaction, before unlinking changes row statuses.
        val plan=TransactionDeletion.plan(ids,allTransactions(),allAccounts(),reverseCovered,includeLinked)
        require(expectedPlan==null||expectedPlan==plan) { "The transactions or account balances changed. Reopen the deletion preview." }
        require(plan.errors.isEmpty()) { plan.errors.joinToString("\n") }
        val deletedIds=plan.deleted.map{it.id}
        if(deletedIds.isEmpty())return 0
        plan.impacts.filter{it.snapshotChanged}.forEach{impact->
            check(correctSavedBalance(impact.account.id,impact.snapshotAfter)==1) { "Account disappeared during deletion." }
        }
        val referenced=plan.retainedForReview.mapNotNull{it.matchedTransactionId}.toSet()
        plan.deleted.filter{it.transferGroupId!=null||it.matchedTransactionId!=null||it.id in referenced}.forEach{unlinkTransfer(it.id)}
        // Tombstones prevent deleted bank/CSV notifications from being silently imported again.
        // Batch every query to stay below SQLite's bind limit (dismissals use the list twice).
        deletedIds.chunked(400).forEach{batch->
            reassignReceipts(batch,null)
            deleteTransferDismissalsFor(batch)
            removeTransactions(batch)
        }
        return deletedIds.size
    }

    @Query("SELECT EXISTS(SELECT 1 FROM transaction_splits WHERE transactionId=:id UNION ALL SELECT 1 FROM transaction_notes WHERE transactionId=:id UNION ALL SELECT 1 FROM refund_links WHERE refundId=:id OR purchaseId=:id UNION ALL SELECT 1 FROM manual_edit_history WHERE transactionId=:id)")
    suspend fun hasPlanningDetails(id: Long): Boolean

    @androidx.room.Transaction
    suspend fun mergeDuplicateRecords(keepId: Long, mergedRawText: String, duplicateIds: List<Long>) {
        val keeper = transactionById(keepId) ?: return
        val copies = duplicateIds.distinct().filter { it != keepId }.mapNotNull { transactionById(it) }
        require(copies.none { hasPlanningDetails(it.id) }) { "A possible duplicate has splits, notes, or a refund link. Keep that record or remove its details before merging." }
        require(copies.all { it.transferGroupId == null && it.matchedTransactionId == null && ImportReconciler.possible(keeper, it) }) {
            "These records are no longer compatible duplicates."
        }
        updateMergedTransactionProvenance(keepId, mergedRawText)
        if (keeper.status == "DUPLICATE_REVIEW") updateClassification(keepId, "REVIEW", keeper.kind, keeper.category)
        if (copies.isNotEmpty()) {
            val ids = copies.map { it.id }
            reassignReceipts(ids, keepId)
            // Carry explicit no-link decisions and dismissed pair partners over to the surviving ID.
            if (copies.any { it.linkIgnored } && keeper.transferGroupId == null) markLinkIgnored(keepId)
            val removed = ids.toSet()
            allTransferDismissals().filter { it.leftId in removed || it.rightId in removed }.forEach { pair ->
                val left = if (pair.leftId in removed) keepId else pair.leftId
                val right = if (pair.rightId in removed) keepId else pair.rightId
                if (left != right) saveTransferDismissal(TransferDismissal.of(left, right))
            }
            ids.chunked(400).forEach { deleteTransferDismissalsFor(it) }
            removeTransactions(ids)
        }
    }

    @Query("UPDATE transactions SET merchant=:merchant, rawText=:raw WHERE id=:id")
    suspend fun cleanMerchantRow(id: Long, merchant: String, raw: String)

    @androidx.room.Transaction
    suspend fun cleanExistingMerchants() {
        allTransactions().forEach { tx ->
            val cleaned = CategoryEngine.cleanMerchant(tx.merchant)
            if (cleaned != tx.merchant) cleanMerchantRow(tx.id, cleaned,
                (tx.rawText + "\n[Original merchant] " + tx.merchant).take(16000))
        }
    }

    @androidx.room.Transaction
    suspend fun reconcileExistingExact(): Int {
        var merged = 0
        allTransactions().filter { it.externalFingerprint.isNotBlank() && it.transferGroupId == null && it.matchedTransactionId == null }
            .groupBy { it.externalFingerprint }.values.filter { it.size > 1 }.forEach { group ->
                val keeper = group.sortedWith(compareByDescending<Transaction> { it.userConfirmed }.thenByDescending { it.status == "POSTED" }.thenBy { it.id }).first()
                val copies = group.filter { it.id != keeper.id && ImportReconciler.possible(keeper,it) && !hasPlanningDetails(it.id) }
                if (copies.isNotEmpty()) {
                    mergeDuplicateRecords(keeper.id, (keeper.rawText + copies.joinToString("\n") { "\n[Merged exact replay] " + it.rawText }).take(16000), copies.map { it.id })
                    merged += copies.size
                }
            }
        return merged
    }

    @Query("UPDATE accounts SET balanceMinor=:balance, updatedAt=:asOf, snapshotRecordedAt=:recordedAt WHERE id=:id AND updatedAt<=:asOf")
    suspend fun updateAccountSnapshotIfNewer(id: String, balance: Long, asOf: Long, recordedAt: Long = System.currentTimeMillis()): Int

    @Query("SELECT * FROM categories WHERE name=:name COLLATE NOCASE LIMIT 1")
    suspend fun findCategory(name: String): Category?

    @Query("UPDATE transactions SET category=:target WHERE category=:source")
    suspend fun reassignTransactionsForCategory(source: String, target: String)

    @Query("UPDATE merchant_rules SET category=:target WHERE category=:source")
    suspend fun reassignMerchantRulesForCategory(source: String, target: String)

    @Query("DELETE FROM categories WHERE name=:name")
    suspend fun deleteCategory(name: String)

    @Query("UPDATE transaction_splits SET category=:target WHERE category=:source")
    suspend fun reassignSplitCategories(source: String, target: String)
    @Query("SELECT * FROM monthly_category_limits WHERE category=:source")
    suspend fun monthlyLimitsFor(source: String): List<MonthlyCategoryLimit>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putMonthlyLimit(row: MonthlyCategoryLimit)
    suspend fun copyMonthlyCategoryLimits(source: String, target: String) {
        val targetLimits = monthlyLimitsFor(target).associateBy { it.month }
        monthlyLimitsFor(source).forEach { row -> putMonthlyLimit(row.copy(category=target,amount=Math.addExact(row.amount,targetLimits[row.month]?.amount ?: 0L))) }
    }
    @Query("DELETE FROM monthly_category_limits WHERE category=:source")
    suspend fun deleteMonthlyCategoryLimits(source: String)
    @androidx.room.Transaction
    suspend fun moveAndDeleteCategories(sourceNames: List<String>, targetName: String) {
        insertCategory(Category(targetName))
        sourceNames.distinct().filterNot { it.equals(targetName, ignoreCase = true) }.forEach { source ->
            saveCategoryAlias(CategoryAlias(source, targetName))
            redirectCategoryAliases(source, targetName)
            reassignTransactionsForCategory(source, targetName)
            reassignMerchantRulesForCategory(source, targetName)
            reassignSplitCategories(source,targetName); copyMonthlyCategoryLimits(source,targetName); deleteMonthlyCategoryLimits(source)
            deleteCategory(source)
        }
    }

    @androidx.room.Transaction
    suspend fun renameCategory(sourceName: String, newName: String) {
        val source = findCategory(sourceName) ?: return
        val cleaned = newName.trim()
        if (cleaned.isBlank() || cleaned.equals(sourceName, ignoreCase = true)) return
        require(findCategory(cleaned) == null) { "That category already exists. Use Merge instead." }
        insertCategory(source.copy(name=cleaned, budgetGroup=source.budgetGroup.ifBlank { BudgetGroups.automatic(source.name).name }))
        saveCategoryAlias(CategoryAlias(sourceName, cleaned))
        redirectCategoryAliases(sourceName, cleaned)
        reassignTransactionsForCategory(sourceName, cleaned)
        reassignMerchantRulesForCategory(sourceName, cleaned)
        reassignSplitCategories(sourceName,cleaned); copyMonthlyCategoryLimits(sourceName,cleaned); deleteMonthlyCategoryLimits(sourceName)
        deleteCategory(sourceName)
    }

    suspend fun deleteTransaction(id: Long) = deleteTransactions(listOf(id))

    @Query("UPDATE transactions SET accountId=NULL WHERE accountId=:accountId")
    suspend fun detachAccount(accountId: String)

    @androidx.room.Transaction
    suspend fun removeAccount(accountId: String) {
        allTransactions().filter { it.accountId == accountId && it.transferGroupId != null }.forEach { unlinkTransfer(it.id) }
        detachAccount(accountId)
        deleteHoldingsForAccount(accountId)
        deleteAccount(accountId)
    }

    @Query("UPDATE transactions SET status='REVIEW' WHERE id IN (:ids) AND status='DUPLICATE_REVIEW'")
    suspend fun keepDistinct(ids: List<Long>)

    @androidx.room.Transaction
    suspend fun replaceBackup(tx: List<Transaction>, cats: List<Category>, accounts: List<FinancialAccount>,
        holdings: List<AssetHolding>, rules: List<MerchantRule>, receipts: List<ImportReceipt>, aliases: List<CategoryAlias>, dismissals: List<TransferDismissal> = emptyList()) {
        clearTransferDismissals(); clearImportBatchItems(); clearImportBatches(); clearReceipts(); clearCategoryAliases(); clearTransactions(); clearCategories(); clearMerchantRules(); clearHoldings(); clearAccounts()
        restoreAccounts(accounts); restoreTransactions(tx); restoreCategories(cats); restoreHoldings(holdings); restoreMerchantRules(rules)
        restoreReceipts(receipts); restoreCategoryAliases(aliases); restoreTransferDismissals(dismissals)
    }
    @Query("DELETE FROM transactions") suspend fun clearTransactions()
    @Query("DELETE FROM categories") suspend fun clearCategories()
    @Query("DELETE FROM merchant_rules") suspend fun clearMerchantRules()
    @Query("DELETE FROM accounts") suspend fun clearAccounts()
    @Query("DELETE FROM asset_holdings") suspend fun clearHoldings()
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreTransactions(rows: List<Transaction>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreCategories(rows: List<Category>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreMerchantRules(rows: List<MerchantRule>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreAccounts(rows: List<FinancialAccount>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreHoldings(rows: List<AssetHolding>)

}
