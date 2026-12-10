// Copyright (C) 2026 Acoustic, L.P. All rights reserved.
//
// NOTICE: This file contains material that is confidential and proprietary to
// Acoustic, L.P. and/or other developers. No license is granted under any intellectual or
// industrial property rights of Acoustic, L.P. except as may be provided in an agreement with
// Acoustic, L.P. Any unauthorized copying or distribution of content from this file is
// prohibited.

import Foundation

/// Objective-C entry point for the launch hook in `AcousticConnectRNLaunch.m`.
///
/// The hybrid object itself cannot be reached from Objective-C — it is a
/// Nitro Swift class, not an `NSObject` — so this thin class carries the call.
/// The stable Objective-C name lets the `.m` declare the class itself instead
/// of importing the generated Swift header, which this pod's C++ interop makes
/// unusable from Objective-C.
@objc(AcousticConnectRNLaunch)
final class AcousticConnectRNLaunch: NSObject {

    /// Called synchronously on the main thread from the
    /// `UIApplication.didFinishLaunchingNotification` observer.
    @objc static func applicationDidFinishLaunching() {
        MainActor.assumeIsolated {
            HybridAcousticConnectRN.enableAtLaunchIfPushEnabled()
        }
    }
}
