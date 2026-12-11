package com.twinview.app.ui.assistant

import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.view.MenuProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.twinview.app.R
import com.twinview.app.databinding.FragmentAssistantBinding
import com.twinview.app.databinding.ItemChatMessageBinding
import com.twinview.app.domain.model.AiConversation
import com.twinview.app.domain.model.AiMessage
import com.twinview.app.domain.model.AiProviderId
import com.twinview.app.domain.model.AiProvidersConfig
import com.twinview.app.domain.model.AiRole
import com.twinview.app.domain.model.Asset
import com.twinview.app.domain.repository.AiRepository
import com.twinview.app.domain.repository.AssetRepository
import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.AppResult
import com.twinview.app.domain.result.getOrNull
import com.twinview.app.domain.usecase.SendAiMessageUseCase
import com.twinview.app.ui.common.Formats
import com.twinview.app.ui.common.LoadState
import com.twinview.app.ui.common.appViewModels
import com.twinview.app.ui.common.collectWhileStarted
import com.twinview.app.ui.common.confirm
import com.twinview.app.ui.common.render
import com.twinview.app.ui.common.showError
import com.twinview.app.ui.common.snack
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ChatItem(val key: String, val role: AiRole, val text: String, val meta: String?, val pending: Boolean)

data class AssistantUi(
    val conversationId: String? = null,
    val asset: Asset? = null,
    val messages: List<ChatItem> = emptyList(),
    val sending: Boolean = false,
    val loadingConversation: LoadState<Unit> = LoadState.Loaded(Unit),
    val providers: AiProvidersConfig? = null,
    val selectedProvider: AiProviderId? = null,
)

sealed interface AssistantEvent {
    data class Error(val error: AppError) : AssistantEvent
    /** Message failed: give the text back to the input box. */
    data class RestoreInput(val text: String) : AssistantEvent
    data class ShowConversations(val items: List<AiConversation>) : AssistantEvent
    data class ShowAssets(val items: List<Asset>) : AssistantEvent
}

class AssistantViewModel(
    handle: SavedStateHandle,
    private val ai: AiRepository,
    private val assets: AssetRepository,
    private val sendMessage: SendAiMessageUseCase,
) : ViewModel() {
    private val _ui = MutableStateFlow(AssistantUi())
    val ui: StateFlow<AssistantUi> = _ui.asStateFlow()
    private val _events = Channel<AssistantEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    init {
        handle.get<String>("assetId")?.let(::linkAsset)
        viewModelScope.launch {
            ai.providers().getOrNull()?.let { cfg -> _ui.update { it.copy(providers = cfg) } }
        }
    }

    fun linkAsset(id: String?) {
        if (id == null) { _ui.update { it.copy(asset = null) }; return }
        viewModelScope.launch {
            when (val r = assets.getAsset(id)) {
                is AppResult.Success -> _ui.update { it.copy(asset = r.data) }
                is AppResult.Failure -> _events.send(AssistantEvent.Error(r.error))
            }
        }
    }

    fun chooseAsset() = viewModelScope.launch {
        when (val r = assets.listAssets()) {
            is AppResult.Success -> _events.send(AssistantEvent.ShowAssets(r.data))
            is AppResult.Failure -> _events.send(AssistantEvent.Error(r.error))
        }
    }

    fun selectProvider(p: AiProviderId?) = _ui.update { it.copy(selectedProvider = p) }

    fun send(text: String) {
        val s = _ui.value
        if (s.sending || text.isBlank()) return
        val pendingKey = "pending-" + System.nanoTime()
        _ui.update {
            it.copy(sending = true, messages = it.messages + ChatItem(pendingKey, AiRole.USER, text.trim(), null, pending = true))
        }
        viewModelScope.launch {
            when (val r = sendMessage(s.conversationId, s.asset?.id, text, s.selectedProvider)) {
                is AppResult.Success -> {
                    val reply = r.data
                    _ui.update { cur ->
                        cur.copy(
                            sending = false,
                            conversationId = reply.conversationId,
                            messages = cur.messages.filterNot { it.key == pendingKey } +
                                reply.userMessage.toItem() + reply.assistantMessage.toItem(),
                        )
                    }
                }
                is AppResult.Failure -> {
                    _ui.update { cur -> cur.copy(sending = false, messages = cur.messages.filterNot { it.key == pendingKey }) }
                    _events.send(AssistantEvent.RestoreInput(text))
                    _events.send(AssistantEvent.Error(r.error))
                }
            }
        }
    }

    fun newChat() = _ui.update { it.copy(conversationId = null, messages = emptyList(), loadingConversation = LoadState.Loaded(Unit)) }

    fun showHistory() = viewModelScope.launch {
        when (val r = ai.listConversations()) {
            is AppResult.Success -> _events.send(AssistantEvent.ShowConversations(r.data))
            is AppResult.Failure -> _events.send(AssistantEvent.Error(r.error))
        }
    }

    fun openConversation(c: AiConversation) {
        _ui.update { it.copy(conversationId = c.id, messages = emptyList(), loadingConversation = LoadState.Loading) }
        linkAsset(c.assetId)
        viewModelScope.launch {
            when (val r = ai.listMessages(c.id)) {
                is AppResult.Success -> _ui.update { it.copy(messages = r.data.map { m -> m.toItem() }, loadingConversation = LoadState.Loaded(Unit)) }
                is AppResult.Failure -> _ui.update { it.copy(loadingConversation = LoadState.Failed(r.error)) }
            }
        }
    }

    fun deleteConversation(c: AiConversation) = viewModelScope.launch {
        when (val r = ai.deleteConversation(c.id)) {
            is AppResult.Success -> if (_ui.value.conversationId == c.id) newChat()
            is AppResult.Failure -> _events.send(AssistantEvent.Error(r.error))
        }
    }

    private fun AiMessage.toItem() = ChatItem(
        key = id, role = role, text = content,
        meta = if (role == AiRole.ASSISTANT) listOfNotNull(provider?.displayName, model).joinToString(" · ").ifEmpty { null } else null,
        pending = false,
    )
}

class ChatAdapter : ListAdapter<ChatItem, ChatAdapter.VH>(Diff) {
    class VH(val b: ItemChatMessageBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemChatMessageBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = getItem(position)
        val user = item.role == AiRole.USER
        holder.b.row.gravity = if (user) Gravity.END else Gravity.START
        (holder.b.bubble.layoutParams as LinearLayout.LayoutParams).gravity = if (user) Gravity.END else Gravity.START
        holder.b.bubble.setBackgroundResource(if (user) R.drawable.bg_chat_user else R.drawable.bg_chat_assistant)
        holder.b.bubble.alpha = if (item.pending) 0.6f else 1f
        holder.b.tvText.text = item.text
        holder.b.tvMeta.visibility = if (item.meta == null) View.GONE else View.VISIBLE
        holder.b.tvMeta.text = item.meta
    }

    object Diff : DiffUtil.ItemCallback<ChatItem>() {
        override fun areItemsTheSame(o: ChatItem, n: ChatItem) = o.key == n.key
        override fun areContentsTheSame(o: ChatItem, n: ChatItem) = o == n
    }
}

class AssistantFragment : Fragment() {
    private var _b: FragmentAssistantBinding? = null
    private val b get() = _b!!
    private val vm by appViewModels { c, h -> AssistantViewModel(h, c.aiRepository, c.assetRepository, c.sendAiMessage) }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentAssistantBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val adapter = ChatAdapter()
        b.rvMessages.layoutManager = LinearLayoutManager(requireContext()).apply { stackFromEnd = true }
        b.rvMessages.adapter = adapter
        b.btnSend.setOnClickListener {
            val text = b.etMessage.text?.toString().orEmpty()
            if (text.isNotBlank()) { vm.send(text); b.etMessage.setText("") }
        }
        b.chipAsset.setOnClickListener { vm.chooseAsset() }
        b.chipAsset.setOnCloseIconClickListener { vm.linkAsset(null) }
        b.btnProvider.setOnClickListener { chooseProvider() }

        requireActivity().addMenuProvider(object : MenuProvider {
            override fun onCreateMenu(menu: Menu, inflater: MenuInflater) = inflater.inflate(R.menu.menu_assistant, menu)
            override fun onMenuItemSelected(item: MenuItem): Boolean = when (item.itemId) {
                R.id.actionNewChat -> { vm.newChat(); true }
                R.id.actionHistory -> { vm.showHistory(); true }
                else -> false
            }
        }, viewLifecycleOwner, Lifecycle.State.RESUMED)

        collectWhileStarted(vm.ui) { ui ->
            adapter.submitList(ui.messages) { if (ui.messages.isNotEmpty()) b.rvMessages.scrollToPosition(ui.messages.size - 1) }
            val loading = ui.loadingConversation
            b.state.render(loading, isEmpty = false, emptyText = "") { vm.newChat() }
            b.emptyIntro.visibility = if (ui.messages.isEmpty() && loading is LoadState.Loaded) View.VISIBLE else View.GONE
            b.tvThinking.visibility = if (ui.sending) View.VISIBLE else View.GONE
            b.btnSend.isEnabled = !ui.sending
            b.chipAsset.text = ui.asset?.let { getString(R.string.assistant_context_asset, it.name) } ?: getString(R.string.assistant_context_none)
            b.chipAsset.isCloseIconVisible = ui.asset != null
            b.btnProvider.text = ui.selectedProvider?.displayName ?: getString(R.string.assistant_provider_auto)
        }
        collectWhileStarted(vm.events) { e ->
            when (e) {
                is AssistantEvent.Error -> showError(e.error)
                is AssistantEvent.RestoreInput -> if (b.etMessage.text.isNullOrEmpty()) b.etMessage.setText(e.text)
                is AssistantEvent.ShowConversations -> showConversations(e.items)
                is AssistantEvent.ShowAssets -> showAssets(e.items)
            }
        }
    }

    private fun chooseProvider() {
        val cfg = vm.ui.value.providers
        if (cfg == null || cfg.providers.isEmpty()) { snack(getString(R.string.assistant_unavailable)); return }
        val options = listOf<AiProviderId?>(null) + cfg.providers.map { it.id }
        val labels = listOf(getString(R.string.assistant_provider_auto)) + cfg.providers.map { "${it.id.displayName} (${it.model})" }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.assistant_provider)
            .setSingleChoiceItems(labels.toTypedArray(), options.indexOf(vm.ui.value.selectedProvider)) { d, i ->
                vm.selectProvider(options[i]); d.dismiss()
            }
            .show()
    }

    private fun showAssets(items: List<Asset>) {
        if (items.isEmpty()) { snack(getString(R.string.no_assets_yet)); return }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.assistant_link_asset)
            .setItems(items.map { "${it.name} · ${it.serialNumber}" }.toTypedArray()) { _, i -> vm.linkAsset(items[i].id) }
            .show()
    }

    private fun showConversations(items: List<AiConversation>) {
        if (items.isEmpty()) { snack(getString(R.string.assistant_no_history)); return }
        val labels = items.map { "${it.title}\n${Formats.dateTime(it.updatedAt)}" }.toTypedArray()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.assistant_history)
            .setItems(labels) { _, i -> vm.openConversation(items[i]) }
            .setNeutralButton(R.string.close, null)
            .show()
            .listView?.setOnItemLongClickListener { _, _, pos, _ ->
                confirm(R.string.delete, getString(R.string.assistant_delete_conversation), R.string.delete) { vm.deleteConversation(items[pos]) }
                true
            }
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }
}

