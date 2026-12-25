package net.ryuya_dev.accessibilitykeeper

import dev.ryuya.xposedkit.InlineDeoptimizer
import org.luckypray.dexkit.DexKitBridge

/**
 * AccessibilityKeeper の各機能向け DexKit リゾルバー群。 services.jar 内の AccessibilityManagerService /
 * Connection 系クラスを機能単位で解決する。
 */
internal object AccessibilityDexResolvers {
    const val FEATURE_FORCE_STOP = "accessibility_force_stop"
    const val FEATURE_BINDER_DIED = "accessibility_binder_died"

    val features = setOf(FEATURE_FORCE_STOP, FEATURE_BINDER_DIED)

    /** 記述子を一行ずつ保存し、実際のフック先と署名が一致する場合だけ復元する。 */
    internal fun callers(bindings: Map<String, String>, target: String): List<String> =
        InlineDeoptimizer.decodeCallers(
                bindings.filterKeys { it == "sig" || it.toIntOrNull() != null },
                target,
            )
            .orEmpty()

    private fun directCallers(bridge: DexKitBridge, target: String): Map<String, String> {
        val method = bridge.getMethodData(target) ?: return emptyMap()
        val callers =
            method.callers
                .asSequence()
                .filterNot { it.isStaticInitializer }
                .map { it.descriptor }
                .filterNot { it == target }
                .distinct()
                .sorted()
                .toList()
        return InlineDeoptimizer.encodeCallers(target, callers, chunkSize = 1)
    }

    private fun descriptor(name: String): String = "L${name.replace('.', '/')};"

    /** アプリプロセス側の DexKitProvider から呼び出される機能別スキャン実装。 */
    internal fun scanFeature(feature: String, bridge: DexKitBridge): Map<String, String>? =
        when (feature) {
            FEATURE_FORCE_STOP -> scanForceStop(bridge)
            FEATURE_BINDER_DIED -> scanBinderDied(bridge)
            else -> null
        }

    private fun scanForceStop(bridge: DexKitBridge): Map<String, String>? {
        val userState =
            bridge
                .findClass {
                    searchPackages("com.android.server.accessibility")
                    matcher {
                        fields {
                            add {
                                name = "mEnabledServices"
                                type = "java.util.Set"
                            }
                            add {
                                name = "mBindingServices"
                                type = "java.util.Set"
                            }
                            add {
                                name = "mCrashedServices"
                                type = "java.util.Set"
                            }
                            add {
                                name = "mUserId"
                                type = "int"
                            }
                        }
                    }
                }
                .singleOrNull()
                ?.name ?: return null

        val manager =
            bridge
                .findClass {
                    searchPackages("com.android.server.accessibility")
                    matcher {
                        fields {
                            add {
                                name = "mContext"
                                type = "android.content.Context"
                            }
                        }
                        methods {
                            add {
                                name = "onPackagesForceStoppedLocked"
                                paramTypes("java.lang.String[]", userState)
                                returnType = "boolean"
                            }
                            add {
                                name = "getCurrentUserState"
                                returnType = userState
                                paramCount = 0
                            }
                        }
                    }
                }
                .singleOrNull()
                ?.name ?: return null

        val target =
            "${descriptor(manager)}->onPackagesForceStoppedLocked([Ljava/lang/String;${descriptor(userState)})Z"
        return mapOf("manager" to manager, "userState" to userState) + directCallers(bridge, target)
    }

    private fun scanBinderDied(bridge: DexKitBridge): Map<String, String>? {
        val abstractConnection =
            bridge
                .findClass {
                    searchPackages("com.android.server.accessibility")
                    matcher {
                        fields {
                            add {
                                name = "mComponentName"
                                type = "android.content.ComponentName"
                            }
                            add { name = "mSystemSupport" }
                        }
                    }
                }
                .singleOrNull()
                ?.name ?: return null

        val serviceConnection =
            bridge
                .findClass {
                    searchPackages("com.android.server.accessibility")
                    matcher {
                        superClass = abstractConnection
                        fields {
                            add {
                                name = "mIntent"
                                type = "android.content.Intent"
                            }
                        }
                        methods {
                            add {
                                name = "binderDied"
                                returnType = "void"
                                paramCount = 0
                            }
                            add {
                                name = "disableSelf"
                                returnType = "void"
                                paramCount = 0
                            }
                        }
                    }
                }
                .singleOrNull()
                ?.name ?: return null

        return mapOf(
            "abstractConnection" to abstractConnection,
            "serviceConnection" to serviceConnection,
        ) + directCallers(bridge, "${descriptor(serviceConnection)}->binderDied()V")
    }
}
