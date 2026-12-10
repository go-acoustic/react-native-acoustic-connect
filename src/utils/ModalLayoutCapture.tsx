/********************************************************************************************
* Copyright (C) 2026 Acoustic, L.P. All rights reserved.
*
* NOTICE: This file contains material that is confidential and proprietary to
* Acoustic, L.P. and/or other developers. No license is granted under any intellectual or
* industrial property rights of Acoustic, L.P. except as may be provided in an agreement with
* Acoustic, L.P. Any unauthorized copying or distribution of content from this file is
* prohibited.
********************************************************************************************/

import React, { useCallback, useEffect, useRef, useState } from 'react';
import { findNodeHandle, Platform } from 'react-native';

/** The native calls the wrapper makes, by the React tag of the modal's host view. */
export type ModalLayoutBridge = {
  /** Lays out the modal now shown (`logModalLayout`). */
  log: (viewTag: number) => boolean;
  /**
   * The modal is about to close: sends its layout still waiting and resolves
   * once every layout of it was taken (`flushModalLayout`).
   */
  flush: (viewTag: number) => Promise<boolean>;
};

/**
 * Longest a close is held for the modal's layout: a close is never held longer,
 * whatever the native side answers.
 */
export const MODAL_CLOSE_WAIT_MS = 1000;

/** Marks a `Modal` this module already wrapped, so it is never wrapped twice. */
const WRAPPED = '__acousticConnectModal';

type ModalLike = React.ComponentType<any> & { [WRAPPED]?: true };

/** React tag of a host instance: Fabric's `__nativeTag`, Paper's `_nativeTag`, or `findNodeHandle`. */
const tagOf = (instance: any): number | null => {
  const tag = instance?.__nativeTag ?? instance?._nativeTag ?? findNodeHandle(instance);
  return typeof tag === 'number' ? tag : null;
};

/**
 * Passes [instance] on to the app's own `ref`, whichever kind it is, and returns
 * the cleanup a React 19 callback ref may hand back.
 */
const forwardRef = (ref: any, instance: any): (() => void) | undefined => {
  if (typeof ref === 'function') {
    const cleanup = ref(instance);
    return typeof cleanup === 'function' ? cleanup : undefined;
  }
  if (ref != null && typeof ref === 'object') {
    ref.current = instance;
  }
  return undefined;
};

/**
 * Wraps React Native's `Modal` so that each time it is shown, its dialog is laid
 * out through [bridge], and a layout still waiting is taken before it closes.
 *
 * - **Show:** the wrapper's `onShow` step runs before the app's.
 * - **Close:** when `visible` turns false, the original `Modal` is kept shown
 *   until [ModalLayoutBridge.flush] resolves, for at most
 *   [MODAL_CLOSE_WAIT_MS]: once dismissed, a dialog can no longer be laid
 *   out. Every close of a React Native modal, the back button's included, goes
 *   through `visible`. `visible` turning true again during the wait cancels
 *   the close.
 * - **Unmount:** a modal removed from the tree while shown cannot be held, so
 *   its waiting layout is sent at once, and may lose the race with the dismiss.
 *
 * Every prop, the app's `onShow` and its `ref` reach the original `Modal`
 * unchanged, except `visible` during a held close.
 */
export function wrapModal(OriginalModal: ModalLike, bridge: ModalLayoutBridge): ModalLike {
  if (OriginalModal[WRAPPED]) {
    return OriginalModal;
  }

  const flush = (tag: number | null): Promise<boolean> => {
    if (tag == null) {
      return Promise.resolve(false);
    }
    try {
      return bridge.flush(tag);
    } catch (error: Error | any) {
      console.log('flushModalLayout error: ', error?.message);
      return Promise.resolve(false);
    }
  };

  function Modal({ ref, onShow, visible, ...props }: any): React.JSX.Element {
    const host = useRef<any>(null);
    // The host's tag, kept past an unmount, when the ref is already cleared.
    const lastTag = useRef<number | null>(null);
    // React Native's Modal is shown when `visible` is left out.
    const wanted = visible !== false;
    const [shown, setShown] = useState(wanted);
    if (wanted && !shown) {
      setShown(true);
    }
    const closing = shown && !wanted;

    const setRef = useCallback(
      (instance: any) => {
        host.current = instance;
        if (instance != null) {
          lastTag.current = tagOf(instance);
        }
        const cleanup = forwardRef(ref, instance);
        if (cleanup) {
          return () => {
            host.current = null;
            cleanup();
          };
        }
        return undefined;
      },
      [ref]
    );

    const handleShow = useCallback(
      (event: any) => {
        try {
          const tag = tagOf(host.current);
          if (tag != null) {
            bridge.log(tag);
          }
        } catch (error: Error | any) {
          console.log('logModalLayout error: ', error?.message);
        }
        onShow?.(event);
      },
      [onShow]
    );

    useEffect(() => {
      if (!closing) {
        return undefined;
      }
      let held = true;
      const close = () => {
        if (held) {
          held = false;
          setShown(false);
        }
      };
      const timer = setTimeout(close, MODAL_CLOSE_WAIT_MS);
      flush(lastTag.current).then(close, close);
      return () => {
        held = false;
        clearTimeout(timer);
      };
    }, [closing]);

    // Removed from the tree while shown: no close to hold, but the waiting
    // layout is still sent.
    const shownRef = useRef(shown);
    shownRef.current = shown;
    useEffect(
      () => () => {
        if (shownRef.current) {
          flush(lastTag.current).catch(() => undefined);
        }
      },
      []
    );

    return <OriginalModal {...props} visible={shown} ref={setRef} onShow={handleShow} />;
  }

  // Keep what React Native hangs on its own `Modal` (`displayName`, `Context`).
  Object.assign(Modal, OriginalModal);
  Modal.displayName = OriginalModal.displayName ?? 'Modal';
  (Modal as ModalLike)[WRAPPED] = true;
  return Modal as ModalLike;
}

/**
 * Makes every `<Modal>` an app renders from `react-native` lay out its dialog
 * when shown and before it closes, on Android: a modal there is a dialog
 * window outside the activity's view tree, which the screen capture never sees. iOS captures a
 * presented modal by itself, so nothing is installed there.
 *
 * Redefines the `Modal` export of the `react-native` module, the way
 * `DialogListener` replaces `Alert.alert`. React Native exports it through a
 * configurable getter, and an app reads `Modal` from that module object at
 * render time, so the wrapper is what it renders. The original `Modal` is
 * required only on first use, as before.
 *
 * @returns Whether the export was redefined: false off Android, when it was
 *   already, or when React Native's export cannot be redefined.
 */
export function installModalLayoutCapture(
  bridge: ModalLayoutBridge,
  reactNative: any = require('react-native'),
  platform: string = Platform.OS
): boolean {
  if (platform !== 'android') {
    return false;
  }
  const descriptor = Object.getOwnPropertyDescriptor(reactNative, 'Modal');
  if (descriptor == null || !descriptor.configurable) {
    console.log('installModalLayoutCapture: react-native Modal cannot be redefined; modals are not laid out');
    return false;
  }
  if ((descriptor.get as any)?.[WRAPPED]) {
    return false;
  }
  let wrapped: ModalLike | undefined;
  const get = () => {
    if (wrapped == null) {
      const original: ModalLike = descriptor.get ? descriptor.get.call(reactNative) : descriptor.value;
      wrapped = original == null ? original : wrapModal(original, bridge);
    }
    return wrapped;
  };
  (get as any)[WRAPPED] = true;
  Object.defineProperty(reactNative, 'Modal', {
    configurable: true,
    enumerable: descriptor.enumerable ?? true,
    get,
  });
  return true;
}
