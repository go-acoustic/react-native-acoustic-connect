//
// Copyright (C) 2026 Acoustic, L.P. All rights reserved.
//
// NOTICE: This file contains material that is confidential and proprietary to
// Acoustic, L.P. and/or other developers. No license is granted under any
// intellectual or industrial property rights of Acoustic, L.P. except as may
// be provided in an agreement with Acoustic, L.P. Any unauthorized copying or
// distribution of content from this file is prohibited.
//

import UIKit

/// Finds the native view behind a React tag.
///
/// Fabric sets each component view's `tag` to its React tag, so a search by
/// tag from the foreground windows finds it. Kept apart from
/// `HybridAcousticConnectRN` so the UnitTests test_spec can compile it
/// directly (see the podspec).
enum ConnectRNViewLookup {

    /// The view tagged `tag` in `windows`, searched in order, or nil.
    ///
    /// A tag of 0 or less is no React tag: every view starts at 0, and
    /// `viewWithTag(0)` would return the window itself.
    @MainActor
    static func view(withTag tag: Int, in windows: [UIWindow]) -> UIView? {
        guard tag > 0 else { return nil }
        for window in windows {
            if let view = window.viewWithTag(tag) {
                return view
            }
        }
        return nil
    }

    /// The windows of the foreground-active scenes, key window first.
    @MainActor
    static func foregroundWindows() -> [UIWindow] {
        let windows = UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .filter { $0.activationState == .foregroundActive }
            .flatMap { $0.windows }
        return windows.filter { $0.isKeyWindow } + windows.filter { !$0.isKeyWindow }
    }
}
