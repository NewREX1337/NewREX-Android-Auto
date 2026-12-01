// NewREX Android Auto — Copyright (C) 2026 NewREX — GPL-3.0-or-later (bkz. NOTICE.md)
package com.newrex.auto

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template

/**
 * Android Auto'nun kendi klavyesi (park halindeyken). Bizim çizdiğimiz klavyede hızlı yazınca Android Auto ardışık
 * dokunuşları "yakınlaştır" hareketine çevirip ikinci harfin yerini bildirmiyor; kendi klavyesi ise hızlı yazmaya
 * izin veriyor. Sürüş sırasında Android Auto kendi klavyesini kilitlediği için o zaman bizim klavye kullanılır.
 */
object NativeKeyboard {
    class Request(
        val hint: String,
        val initial: String,
        /** Yazdıkça öneri: (yazı, göster(satırlar, seçilince)) */
        val suggest: ((String, (List<Pair<String, String>>, (Int) -> Unit) -> Unit) -> Unit)?,
        val onDone: (String) -> Unit,
    )

    /** Araç ekranı oturumu açıkken doldurulur: isteği Android Auto'nun arama ekranı olarak açar. */
    @Volatile var launcher: ((Request) -> Unit)? = null

    fun available() = launcher != null && !DriveState.driving.value

    fun open(r: Request) { launcher?.invoke(r) }
}

/** Android Auto'nun arama şablonu: üstte yazı kutusu ve kendi klavyesi, altta (varsa) öneriler. */
class NativeInputScreen(carContext: CarContext, private val req: NativeKeyboard.Request) : Screen(carContext) {
    private var rows: List<Pair<String, String>> = emptyList()
    private var pick: ((Int) -> Unit)? = null

    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
        rows.take(6).forEachIndexed { i, (title, sub) ->
            list.addItem(Row.Builder().setTitle(title.ifBlank { " " }).apply { if (sub.isNotBlank()) addText(sub) }
                .setOnClickListener {
                    val p = pick
                    screenManager.pop()
                    p?.invoke(i)
                }.build())
        }
        if (rows.isEmpty()) list.setNoItemsMessage(req.hint)
        return SearchTemplate.Builder(object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(searchText: String) {
                val s = req.suggest ?: return
                s(searchText) { r, p -> rows = r; pick = p; invalidate() }
            }

            override fun onSearchSubmitted(searchText: String) {
                screenManager.pop()
                req.onDone(searchText)
            }
        })
            .setInitialSearchText(req.initial)
            .setSearchHint(req.hint)
            .setShowKeyboardByDefault(true)
            .setHeaderAction(Action.BACK)
            .setItemList(list.build())
            .build()
    }
}
