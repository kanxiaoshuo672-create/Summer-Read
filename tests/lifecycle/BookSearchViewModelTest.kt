package com.dsh.watchreader.viewmodel

import com.dsh.watchreader.BookSearch
import com.dsh.watchreader.repository.BookSearchStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BookSearchViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After fun tearDown() = Dispatchers.resetMain()

    private class FakeStore(var fail: Boolean = false) : BookSearchStore {
        var calls = 0
        override fun searchBook(name: String, query: String): List<BookSearch.Result> {
            calls++
            if (fail) throw IllegalStateException("broken index")
            return listOf(BookSearch.Result(1, 2, query.length, "标题", "片段"))
        }
    }

    @Test
    fun initialAndEmptyQueryStatesAreStable() {
        val model = BookSearchViewModel(FakeStore(), "a.txt")
        assertEquals("输入关键词，搜索当前书籍", model.state.value.message)
        model.search("   ", debounce = false)
        assertEquals(emptyList<BookSearch.Result>(), model.state.value.results)
    }

    @Test
    fun searchPublishesResultsAndMessage() = runBlocking {
        val store = FakeStore()
        val model = BookSearchViewModel(store, "a.txt")
        model.search("夏天", debounce = false)
        val deadline = System.currentTimeMillis() + 5_000
        while (model.state.value.results.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertEquals(1, store.calls)
        assertEquals(1, model.state.value.results.size)
        assertTrue(model.state.value.message.contains("找到 1 处"))
    }

    @Test
    fun failureIsRepresentedInStateInsteadOfThrowing() = runBlocking {
        val model = BookSearchViewModel(FakeStore(fail = true), "a.txt")
        model.search("夏天", debounce = false)
        val deadline = System.currentTimeMillis() + 5_000
        while (model.state.value.message == "正在搜索…" && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertEquals("搜索失败，请重试", model.state.value.message)
        assertTrue(model.state.value.results.isEmpty())
    }

    @Test
    fun clearingQueryCancelsPendingSearch() {
        val store = FakeStore()
        val model = BookSearchViewModel(store, "a.txt")
        model.search("夏天", debounce = true)
        model.search("", debounce = false)
        assertEquals(0, store.calls)
        assertEquals(emptyList<BookSearch.Result>(), model.state.value.results)
    }

    @Test
    fun repeatedQueryKeepsLatestState() = runBlocking {
        val store = FakeStore()
        val model = BookSearchViewModel(store, "a.txt")
        model.search("夏", debounce = false)
        // 第一次搜索在 IO 线程启动后才发起第二次，避免测试依赖“IO 任务是否已经
        // 抢到调度”的偶然时序；断言仍然是两次调用且只保留最新结果。
        val firstStarted = System.currentTimeMillis() + 5_000
        while (store.calls < 1 && System.currentTimeMillis() < firstStarted) Thread.sleep(5)
        model.search("夏天", debounce = false)
        val deadline = System.currentTimeMillis() + 5_000
        while (model.state.value.results.size < 1 && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertEquals(2, store.calls)
        assertEquals(1, model.state.value.results.size)
        assertTrue(model.state.value.message.contains("找到 1 处"))
    }
}
