// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.ui

import gg.neighbor.musedive.core.pairing.PairingHistory
import gg.neighbor.musedive.core.pairing.RefreshCategory

fun shouldShowExpiredGuide(paired: Boolean, history: PairingHistory): Boolean =
    !paired && history.lastRefreshResult == RefreshCategory.EXPIRED

/** Shared by create, new-intent and live-state rendering; a wizard already in progress keeps ownership. */
fun shouldEnterExpiredGuide(paired: Boolean, history: PairingHistory,
    onboarding: Boolean, pairingActive: Boolean): Boolean =
    !onboarding && !pairingActive && shouldShowExpiredGuide(paired, history)

/** Android-independent contract for the separate, dismissible re-pairing notification. */
data class PairAgainNotificationModel(val id: Int, val requestCode: Int, val suppressAuto: Boolean,
    val title: String, val text: String, val privateContent: Boolean,
    val publicTitle: String, val publicText: String, val ongoing: Boolean, val autoCancel: Boolean)

fun pairAgainNotificationModel(): PairAgainNotificationModel = PairAgainNotificationModel(
    id = 2, requestCode = 11, suppressAuto = true,
    title = "Direct Talk for Muse", text = "ペアリングが失効したか、サーバー側で解除されました。再ペアリングが必要です。",
    privateContent = true, publicTitle = "Direct Talk for Muse", publicText = "確認が必要です",
    ongoing = false, autoCancel = true)
