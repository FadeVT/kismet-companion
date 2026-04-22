package com.fadevt.kismetcompanion

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.fadevt.kismetcompanion.databinding.FragmentUploadsBinding
import com.fadevt.kismetcompanion.export.WigleUploadsFetcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dedicated Uploads page — mirrors WiGLE's own UploadsFragment. Server-backed:
 * no local DB of transactions, we just fetch `/api/v2/file/transactions` and
 * render what WiGLE currently knows. Endless-scroll pagination, swipe-refresh,
 * and a 30s auto-refresh timer while any row is in-progress.
 */
class UploadsFragment : Fragment() {

    private var _binding: FragmentUploadsBinding? = null
    private val binding get() = _binding!!

    private val adapter = UploadsAdapter()
    private val integerFmt: NumberFormat = NumberFormat.getIntegerInstance()
    private val fetcher = WigleUploadsFetcher()

    private var autoRefreshJob: Job? = null
    private var loadJob: Job? = null
    private var isLoadingPage = false
    private var endReached = false
    private var currentItems = mutableListOf<UploadTransaction>()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentUploadsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.upRecycler.layoutManager = LinearLayoutManager(requireContext())
        binding.upRecycler.adapter = adapter

        binding.upSwipe.setOnRefreshListener { refresh(fromSwipe = true) }

        // Endless-scroll: when we approach the bottom, load the next page. The
        // RecyclerView is hosted in a NestedScrollView, so we listen on the
        // NestedScrollView's scroll change instead of the RecyclerView's.
        (binding.root as? androidx.swiperefreshlayout.widget.SwipeRefreshLayout)?.let {
            // Find the NestedScrollView child and hook a scroll listener.
            val scroll = binding.upRecycler.parent as? androidx.core.widget.NestedScrollView
            scroll?.setOnScrollChangeListener { v, _, scrollY, _, _ ->
                val child = (v as androidx.core.widget.NestedScrollView).getChildAt(0)
                val bottomEdge = child.measuredHeight - v.measuredHeight - 200  // 200px prefetch
                if (scrollY >= bottomEdge && !isLoadingPage && !endReached) {
                    loadNextPage()
                }
            }
        }

        refresh(fromSwipe = false)
    }

    override fun onStart() {
        super.onStart()
        startAutoRefreshIfNeeded()
    }

    override fun onStop() {
        super.onStop()
        autoRefreshJob?.cancel()
        autoRefreshJob = null
    }

    override fun onDestroyView() {
        super.onDestroyView()
        loadJob?.cancel()
        loadJob = null
        _binding = null
    }

    private fun refresh(fromSwipe: Boolean) {
        val creds = readCreds() ?: run {
            binding.upStatus.text = getString(R.string.ws_status_no_creds)
            binding.upSwipe.isRefreshing = false
            return
        }
        currentItems.clear()
        endReached = false
        if (!fromSwipe) binding.upStatus.text = getString(R.string.uploads_loading)
        loadPage(creds, pageStart = 0L)
    }

    private fun loadNextPage() {
        val creds = readCreds() ?: return
        loadPage(creds, pageStart = currentItems.size.toLong())
    }

    private fun loadPage(creds: Pair<String, String>, pageStart: Long) {
        if (isLoadingPage) return
        isLoadingPage = true
        val (apiName, apiToken) = creds
        val pageEnd = pageStart + WigleUploadsFetcher.PAGE_SIZE
        val startMs = System.currentTimeMillis()

        loadJob?.cancel()
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            val result = fetcher.fetch(apiName, apiToken, pageStart, pageEnd)
            val durationMs = System.currentTimeMillis() - startMs
            DevLog.event(
                "uploads_fetch",
                "page_start" to pageStart,
                "page_end" to pageEnd,
                "duration_ms" to durationMs,
                "result" to result.javaClass.simpleName,
            )
            if (_binding == null) return@launch
            binding.upSwipe.isRefreshing = false

            when (result) {
                is WigleUploadsFetcher.Result.Ok -> renderPage(result.page, pageStart)
                is WigleUploadsFetcher.Result.Http -> {
                    binding.upStatus.text = getString(
                        R.string.ws_status_http, result.code, result.body,
                    )
                }
                is WigleUploadsFetcher.Result.Error -> {
                    binding.upStatus.text = getString(R.string.ws_status_error, result.message)
                }
            }
            isLoadingPage = false
            startAutoRefreshIfNeeded()
        }
    }

    private fun renderPage(page: UploadsPage, pageStart: Long) {
        // Queue-depth header
        binding.upQueueLine.text = getString(
            R.string.uploads_queue_format,
            integerFmt.format(page.queue.processing),
            integerFmt.format(page.queue.trilateration),
            integerFmt.format(page.queue.geo),
        )

        if (pageStart == 0L) currentItems.clear()
        currentItems.addAll(page.items)
        adapter.submitList(currentItems.toList())

        // Shorter-than-full page → no more pages to load.
        if (page.items.size < WigleUploadsFetcher.PAGE_SIZE) endReached = true

        binding.upEmpty.visibility = if (currentItems.isEmpty()) View.VISIBLE else View.GONE

        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        binding.upStatus.text = getString(
            R.string.uploads_status_ok,
            stamp,
            integerFmt.format(currentItems.size.toLong()),
        )
    }

    /**
     * Poll every 30s while any visible row is in-progress. Triggered after
     * every load so it self-stops when everything settles to SUCCESS/FAILED.
     */
    private fun startAutoRefreshIfNeeded() {
        autoRefreshJob?.cancel()
        val anyInProgress = currentItems.any { it.status in UploadTransaction.Status.IN_PROGRESS }
        if (!anyInProgress) return
        autoRefreshJob = viewLifecycleOwner.lifecycleScope.launch {
            while (true) {
                delay(AUTO_REFRESH_MS)
                if (_binding == null) return@launch
                DevLog.event("uploads_refresh", "trigger" to "auto")
                refresh(fromSwipe = false)
            }
        }
    }

    private fun readCreds(): Pair<String, String>? {
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val apiName = prefs.getString("pref_wigle_api_name", "").orEmpty().trim()
        val apiToken = prefs.getString("pref_wigle_api_token", "").orEmpty().trim()
        if (apiName.isBlank() || apiToken.isBlank()) return null
        return apiName to apiToken
    }

    companion object {
        private const val AUTO_REFRESH_MS = 30_000L
    }
}
