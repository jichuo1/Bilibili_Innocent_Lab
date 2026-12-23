// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.BOOL
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.INT
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.cls
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.exactMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.namedField
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.staticSingleton
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.uniqueDeclaredCtor
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal class SponsorSeekAccess private constructor(
    val constructor: Constructor<*>, val create: Method, val invoke: Method, val label: Field, val unit: Any
) {
    companion object {
        const val CLASS = SponsorPlayerAccess.WRAPPER_CLASS + "\$seekTo\$1"
        fun resolve(
            loader: ClassLoader, player: SponsorPlayerAccess, className: String = player.wrapper.declaringClass.name + "\$seekTo\$1"
        ): SponsorSeekAccess? = runCatching {
            val cls = loader.cls(className) ?: return null
            val cont = loader.cls("kotlin.coroutines.Continuation") ?: return null
            val ctor = cls.uniqueDeclaredCtor { it.parameterTypes.contentEquals(arrayOf(player.run.declaringClass, INT, BOOL, cont)) } ?: return null
            val create = Lookup.methodOrNull(cls, "create", Any::class.java, cont)?.takeIf { !Modifier.isStatic(it.modifiers) && cont.isAssignableFrom(it.returnType) } ?: return null
            val invoke = cls.exactMethod("invokeSuspend", Any::class.java, Any::class.java, allowAbstract = true) ?: return null
            val label = cls.namedField("label", INT) ?: return null
            val unit = loader.cls("kotlin.Unit")?.staticSingleton("INSTANCE") ?: return null
            SponsorSeekAccess(ctor, create, invoke, label, unit)
        }.getOrNull()
    }
}
