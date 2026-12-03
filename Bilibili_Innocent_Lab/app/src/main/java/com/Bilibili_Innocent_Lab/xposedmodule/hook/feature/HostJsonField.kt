package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.lang.reflect.Field

/** Resolve the host annotation in its own class loader, once during installation. */
internal fun Field.fastJsonWireName(): String? {
    val annotation = declaredAnnotations.singleOrNull {
        it.annotationClass.java.name == "com.alibaba.fastjson.annotation.JSONField"
    } ?: return null
    val reader = KavaMemberLookup.methodOrNull(annotation.annotationClass.java, "name")
        ?.takeIf { it.returnType == String::class.java } ?: return null
    return reader.invoke(annotation) as? String
}
