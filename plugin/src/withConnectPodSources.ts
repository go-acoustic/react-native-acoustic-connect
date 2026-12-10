// Copyright (C) 2026 Acoustic, L.P. All rights reserved.
//
// NOTICE: This file contains material that is confidential and proprietary to
// Acoustic, L.P. and/or other developers. No license is granted under any
// intellectual or industrial property rights of Acoustic, L.P. except as may
// be provided in an agreement with Acoustic, L.P. Any unauthorized copying or
// distribution of content from this file is prohibited.
import { type ConfigPlugin, withDangerousMod } from '@expo/config-plugins'
import * as fs from 'fs'
import * as path from 'path'

// go-acoustic/PodSpecs is the Acoustic CocoaPods spec repo. CocoaPods trunk
// becomes read-only on 2 December 2026 and receives no later Connect SDK
// versions, so they are published there instead. A podspec dependency cannot
// name its source, so the app's Podfile has to list it.
export const PODSPECS_SOURCE =
  "source 'https://github.com/go-acoustic/PodSpecs.git'"
export const CDN_SOURCE = "source 'https://cdn.cocoapods.org/'"

const MARKER =
  '# @generated CocoaPods sources (react-native-acoustic-connect)'

// Only active lines count: a commented-out source names nothing. Either quote
// style, with or without .git.
const PODSPECS_LINE =
  /^[ \t]*source[ \t]+(['"])https:\/\/github\.com\/go-acoustic\/PodSpecs(?:\.git)?\1/m
const ANY_SOURCE_LINE = /^[ \t]*source[ \t]+['"]/m

/**
 * Puts the PodSpecs source at the top of `podfileContent`.
 *
 * `source` calls are evaluated in order, so prepending makes PodSpecs the
 * first source. CocoaPods merges versions across sources, so versions that
 * exist only on trunk still resolve.
 *
 * When the Podfile declares no source at all (the `expo prebuild` template),
 * the CDN is added as well: declaring any source disables CocoaPods' implicit
 * CDN default, and every other pod would stop resolving.
 *
 * Idempotent: a Podfile with an active PodSpecs line, in either quote style
 * and with or without `.git`, is returned unchanged, whether this mod or the
 * developer added it. A commented-out PodSpecs line does not count.
 */
export function injectPodSources(podfileContent: string): string {
  if (PODSPECS_LINE.test(podfileContent)) {
    return podfileContent
  }
  const declaresSources = ANY_SOURCE_LINE.test(podfileContent)
  const lines = [MARKER, PODSPECS_SOURCE]
  if (!declaresSources) {
    lines.push(CDN_SOURCE)
  }
  return `${lines.join('\n')}\n\n${podfileContent}`
}

/**
 * Expo Config Plugin mod that adds the PodSpecs source to the generated
 * Podfile. Runs in the iOS dangerous-mod phase, after `expo prebuild` has
 * written ios/Podfile.
 */
export const withConnectPodSources: ConfigPlugin<unknown> = (config) =>
  withDangerousMod(config, [
    'ios',
    async (c) => {
      const podfilePath = path.join(c.modRequest.platformProjectRoot, 'Podfile')
      if (!fs.existsSync(podfilePath)) {
        throw new Error(
          `[react-native-acoustic-connect] ios/Podfile not found at ${podfilePath}. ` +
            'The CocoaPods sources mod runs after `expo prebuild` generates the ios/ directory.'
        )
      }
      const current = fs.readFileSync(podfilePath, 'utf8')
      const updated = injectPodSources(current)
      if (updated !== current) {
        fs.writeFileSync(podfilePath, updated, 'utf8')
      }
      return c
    },
  ])
