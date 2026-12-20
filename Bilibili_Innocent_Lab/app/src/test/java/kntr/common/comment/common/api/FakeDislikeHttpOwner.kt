package kntr.common.comment.common.api

import kotlin.coroutines.Continuation

internal object FakeDislikeHttpOwner {
    @JvmStatic
    fun standardOrder(params: Map<String, String>, cont: Continuation<Any>, suppressFold: Boolean): Any = suppressFold

    @JvmStatic
    fun reordered(suppressFold: Boolean, params: Map<String, String>, cont: Continuation<Any>): Any = suppressFold

    @JvmStatic
    fun wrongReturn(params: Map<String, String>, cont: Continuation<Any>, suppressFold: Boolean): String = ""
}
