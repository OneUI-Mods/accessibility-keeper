package net.ryuya_dev.accessibilitykeeper

import org.luckypray.dexkit.DexKitBridge

/**
 * AccessibilityKeeper の各機能向け DexKit リゾルバー群。 services.jar 内の AccessibilityManagerService /
 * Connection 系クラスを機能単位で解決する。
 */
internal object AccessibilityDexResolvers {
    const val FEATURE_FORCE_STOP = "accessibility_force_stop"
    const val FEATURE_BINDER_DIED = "accessibility_binder_died"

    data class ForceStopBindings(val managerClass: String, val userStateClass: String)

    data class BinderDiedBindings(
        val abstractConnectionClass: String,
        val serviceConnectionClass: String,
    )

    /** 機能: accessibility_force_stop */
    fun resolveForceStop(): ForceStopBindings? {
        val raw = DexFeatureCache.resolve(FEATURE_FORCE_STOP) ?: return null
        return ForceStopBindings(
            managerClass = raw["manager"] ?: return null,
            userStateClass = raw["userState"] ?: return null,
        )
    }

    /** 機能: accessibility_binder_died */
    fun resolveBinderDied(): BinderDiedBindings? {
        val raw = DexFeatureCache.resolve(FEATURE_BINDER_DIED) ?: return null
        return BinderDiedBindings(
            abstractConnectionClass = raw["abstractConnection"] ?: return null,
            serviceConnectionClass = raw["serviceConnection"] ?: return null,
        )
    }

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

        return mapOf("manager" to manager, "userState" to userState)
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
        )
    }
}
