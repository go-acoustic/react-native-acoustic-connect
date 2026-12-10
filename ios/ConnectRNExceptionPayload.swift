//
// Copyright (C) 2026 Acoustic, L.P. All rights reserved.
//
// NOTICE: This file contains material that is confidential and proprietary to
// Acoustic, L.P. and/or other developers. No license is granted under any
// intellectual or industrial property rights of Acoustic, L.P. except as may
// be provided in an agreement with Acoustic, L.P. Any unauthorized copying or
// distribution of content from this file is prohibited.
//

import Foundation

/// What `logExceptionEvent` hands the SDK for a JavaScript error.
///
/// Kept apart from `HybridAcousticConnectRN` and free of any SDK import so the
/// UnitTests test_spec can compile it directly (see the podspec).
enum ConnectRNExceptionPayload {

    /// The exception name every JavaScript error is reported under; Android's
    /// bridge posts the same one.
    static let exceptionName = "React Plugin"

    /// Builds the arguments for `logNSExceptionEvent:dataDictionary:isUnhandled:`.
    ///
    /// The exception must not be nil: the SDK reads `name` and `description`
    /// off it, and with none it posts only `unhandled` (CA-161116). It is never
    /// raised, so it has no call stack of its own; the JavaScript stack travels
    /// in `data` as `stacktrace`.
    static func make(message: String, stackInfo: String) -> (exception: NSException, data: [String: Any]) {
        let data: [String: Any] = [
            "type": exceptionName,
            "message": message,
            "stacktrace": stackInfo,
        ]
        let exception = NSException(name: NSExceptionName(exceptionName), reason: message, userInfo: nil)
        return (exception, data)
    }
}
