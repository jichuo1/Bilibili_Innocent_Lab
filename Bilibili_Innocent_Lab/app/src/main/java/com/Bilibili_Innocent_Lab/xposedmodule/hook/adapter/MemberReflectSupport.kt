// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * 适配层通用安全反射原语：集中收束类加载、实例/静态方法与字段/构造器唯一匹配、枚举与单例常量读取，
 * 避免 20+ 定位器与访问器各自重复声明 `typedField`/`method`/`concrete` 等样板辅助。
 */
internal object MemberReflectSupport {

    val INT: Class<*> = Int::class.javaPrimitiveType!!
    val LONG: Class<*> = Long::class.javaPrimitiveType!!
    val FLOAT: Class<*> = Float::class.javaPrimitiveType!!
    val BOOL: Class<*> = Boolean::class.javaPrimitiveType!!

    fun ClassLoader.cls(name: String): Class<*>? = Lookup.classOrNull(this, name)
    fun ClassLoader.iface(name: String): Class<*>? = Lookup.classOrNull(this, name)?.takeIf(Class<*>::isInterface)

    fun Class<*>.isConcrete(): Boolean = !isInterface && !Modifier.isAbstract(modifiers)

    fun Method.isInstanceMethod(): Boolean =
        !Modifier.isStatic(modifiers) && !Modifier.isAbstract(modifiers) && !isBridge

    fun Method.isConcreteInstance(): Boolean = isInstanceMethod() && !isSynthetic

    fun Class<*>.typedField(type: Class<*>, accessible: Boolean = true): Field? =
        Lookup.declaredFields(this, accessible) { !Modifier.isStatic(it.modifiers) && it.type == type }.singleOrNull()

    fun Class<*>.namedField(name: String, type: Class<*>? = null, static: Boolean = false): Field? =
        Lookup.fieldOrNull(this, name)?.takeIf {
            Modifier.isStatic(it.modifiers) == static && (type == null || it.type == type)
        }

    fun Class<*>.staticFinalInt(name: String): Int? = Lookup.fieldOrNull(this, name)?.takeIf {
        Modifier.isStatic(it.modifiers) && Modifier.isFinal(it.modifiers) && it.type == INT
    }?.getInt(null)

    fun Class<*>.staticSingleton(name: String): Any? = Lookup.fieldOrNull(this, name)?.takeIf {
        Modifier.isStatic(it.modifiers) && it.type == this
    }?.get(null)

    fun Class<*>.enumConstant(name: String): Any? = Lookup.fieldOrNull(this, name)?.takeIf {
        isEnum && Modifier.isStatic(it.modifiers) && Modifier.isFinal(it.modifiers) && it.type == this
    }?.get(null)

    fun Class<*>.uniqueDeclaredField(accessible: Boolean = true, pred: (Field) -> Boolean): Field? =
        Lookup.declaredFields(this, accessible, pred).singleOrNull()

    fun Class<*>.uniqueDeclaredMethod(accessible: Boolean = true, pred: (Method) -> Boolean): Method? =
        Lookup.declaredMethods(this, accessible, pred).singleOrNull()

    fun Class<*>.uniqueDeclaredCtor(accessible: Boolean = true, pred: (Constructor<*>) -> Boolean): Constructor<*>? =
        Lookup.declaredConstructors(this, accessible, pred).singleOrNull()

    /** 在类继承链内按精确签名唯一查找方法（支持 static 与抽象分派控制）。 */
    fun Class<*>.findMethod(
        name: String,
        returns: Class<*>,
        vararg args: Class<*>,
        static: Boolean = false,
        allowAbstract: Boolean = false
    ): Method? = Lookup.methods(this, includeSuperclasses = true, makeAccessible = true) {
        it.name == name && it.returnType == returns && it.parameterTypes.contentEquals(args) &&
            Modifier.isStatic(it.modifiers) == static &&
            (!Modifier.isAbstract(it.modifiers) || (!static && allowAbstract)) && !it.isBridge
    }.distinctBy { it.name to it.parameterTypes.toList() }.singleOrNull()

    /** 直接按继承可见签名查找非静态方法（零全表扫描）。 */
    fun Class<*>.inheritedMethod(
        name: String,
        returns: Class<*>,
        vararg args: Class<*>,
        static: Boolean = false
    ): Method? = Lookup.inheritedMethodOrNull(this, name, *args)?.takeIf {
        Modifier.isStatic(it.modifiers) == static && it.returnType == returns
    }

    /** 直接按声明/公开签名查找具体方法。 */
    fun Class<*>.exactMethod(
        name: String,
        returns: Class<*>,
        vararg args: Class<*>,
        static: Boolean = false,
        allowAbstract: Boolean = false
    ): Method? = Lookup.methodOrNull(this, name, *args)?.takeIf {
        Modifier.isStatic(it.modifiers) == static &&
            (allowAbstract || !Modifier.isAbstract(it.modifiers)) && it.returnType == returns
    }
}
