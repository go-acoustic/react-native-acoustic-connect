import React from 'react'
import { Platform, StyleSheet, Text } from 'react-native'
import { useSafeAreaInsets } from 'react-native-safe-area-context'
import { Tabs } from 'expo-router'
import { Colors } from '@shared/theme/colors'

/**
 * Bottom-tab layout — the expo-router equivalent of the bare-workflow demo's
 * `RootNavigator.tsx`. Same three tabs, same brand colors, same emoji icons, so
 * the two apps are visually identical, and the same tab button ids
 * (`tab_notification`, `tab_identity`, `tab_behaviour`) for the e2e suite. The
 * `<Connect>` analytics wrapper lives one level up in `_layout.tsx` (it must
 * sit above the navigation container).
 */
type TabIconProps = { icon: string; focused: boolean }

// Bottom strip the Android launcher takes for its home gesture, measured as
// 32 dp on the CI emulator (API 37, 1080x1920 at 160 dpi): a large screen with
// the taskbar hidden in apps, where Android reports no inset for that strip,
// so the bottom safe-area inset is 0 and a tab tap starts a home gesture.
const ANDROID_GESTURE_AREA_HEIGHT = 32

function TabIcon({ icon, focused }: TabIconProps) {
  return (
    <Text
      style={[
        styles.tabIcon,
        { color: focused ? Colors.periwinkle : Colors.middleGrey },
      ]}
    >
      {icon}
    </Text>
  )
}

export default function TabsLayout() {
  const insets = useSafeAreaInsets()
  const tabBarBottomInset =
    Platform.OS === 'android'
      ? Math.max(insets.bottom, ANDROID_GESTURE_AREA_HEIGHT)
      : insets.bottom
  return (
    <Tabs
      safeAreaInsets={{ bottom: tabBarBottomInset }}
      screenOptions={{
        headerStyle: { backgroundColor: Colors.background },
        headerTitleStyle: { color: Colors.violet, fontWeight: '700' },
        headerShadowVisible: false,
        tabBarActiveTintColor: Colors.periwinkle,
        tabBarInactiveTintColor: Colors.middleGrey,
        tabBarStyle: { backgroundColor: Colors.white },
      }}
    >
      <Tabs.Screen
        name="index"
        options={{
          title: 'Push',
          tabBarButtonTestID: 'tab_notification',
          tabBarIcon: ({ focused }) => <TabIcon icon="🔔" focused={focused} />,
        }}
      />
      <Tabs.Screen
        name="identity"
        options={{
          title: 'Identity',
          tabBarButtonTestID: 'tab_identity',
          tabBarIcon: ({ focused }) => <TabIcon icon="👤" focused={focused} />,
        }}
      />
      <Tabs.Screen
        name="behaviour"
        options={{
          title: 'Behaviour',
          tabBarButtonTestID: 'tab_behaviour',
          tabBarIcon: ({ focused }) => <TabIcon icon="📈" focused={focused} />,
          // `behaviour/` is a nested stack that draws its own header; a second
          // one from the tab navigator would stack two title bars.
          headerShown: false,
        }}
      />
    </Tabs>
  )
}

const styles = StyleSheet.create({
  tabIcon: { fontSize: 18 },
})
