// Copyright (C) 2026 Acoustic, L.P. All rights reserved.
//
// NOTICE: This file contains material that is confidential and proprietary to
// Acoustic, L.P. and/or other developers. No license is granted under any intellectual or
// industrial property rights of Acoustic, L.P. except as may be provided in an agreement with
// Acoustic, L.P. Any unauthorized copying or distribution of content from this file is
// prohibited.

#import <UIKit/UIKit.h>

// Implemented in Swift (AcousticConnectRNLaunch.swift).
@interface AcousticConnectRNLaunch : NSObject
+ (void)applicationDidFinishLaunching;
@end

// Enables the SDK when the app finishes launching, before the JS bundle runs,
// so a notification tap that launched the app reaches the SDK. Lives in the pod
// so apps need no AppDelegate change. `queue:nil` runs the block synchronously
// on the posting (main) thread, before UIKit delivers the notification response.
@interface AcousticConnectRNLaunchObserver : NSObject
@end

@implementation AcousticConnectRNLaunchObserver

+ (void)load {
  [[NSNotificationCenter defaultCenter]
      addObserverForName:UIApplicationDidFinishLaunchingNotification
                  object:nil
                   queue:nil
              usingBlock:^(__unused NSNotification *note) {
                [AcousticConnectRNLaunch applicationDidFinishLaunching];
              }];
}

@end
