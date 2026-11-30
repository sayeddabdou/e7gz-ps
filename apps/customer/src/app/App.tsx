import { type ComponentProps, useCallback, useEffect, useMemo, useRef, useState } from "react";
import { StyleSheet, Text, View } from "react-native";
import { StatusBar } from "expo-status-bar";
import Ionicons from "@expo/vector-icons/Ionicons";
import { createBottomTabNavigator } from "@react-navigation/bottom-tabs";
import { createNavigationContainerRef, DefaultTheme, NavigationContainer, useFocusEffect } from "@react-navigation/native";
import { SafeAreaProvider, SafeAreaView } from "react-native-safe-area-context";
import { nativeTokens } from "@e7gz/tokens/native";
import { createCustomerApiClient, type ApiClient, type RefreshAccessToken } from "../api";
import { createSecureTokenStore, type TokenStore } from "../auth/tokenStore";
import type { ConfigResult } from "../config";
import { DiscoveryScreen } from "../features/discovery";
import { AuthFlow, createCustomerAuthApi } from "../features/auth";
import type { CustomerAuthApi } from "../features/auth/api";
import { MyBookingsScreen } from "../features/my-bookings";
import { TournamentsScreen } from "../features/tournaments";
import { AccountStandingScreen, PointsScreen, ReferralsScreen, WalletScreen } from "../features/rewards";
import { AccountDeletionScreen, createCustomerProfileApi, PasswordResetFlow, ProfileScreen, type CustomerProfileApi } from "../features/profile";
import { BlockedUsersScreen } from "../features/reviews";
import {
  createExpoPushAdapter,
  createPushRegistration,
  createSecurePushRegistrationStore,
  type PushRegistration,
  type PushSetupState,
} from "../features/notifications/pushRegistration";
import { en as t } from "../i18n/en";

type RootTabs = {
  home: undefined;
  tournaments: undefined;
  bookings: undefined;
  profile: undefined;
};

const Tab = createBottomTabNavigator<RootTabs>();
const navigationRef = createNavigationContainerRef<RootTabs>();
type TabIconName = ComponentProps<typeof Ionicons>["name"];

const navigationTheme = {
  ...DefaultTheme,
  colors: {
    ...DefaultTheme.colors,
    primary: nativeTokens.color.brand.primary,
    background: nativeTokens.color.surface.canvas,
    card: nativeTokens.color.surface.raised,
    text: nativeTokens.color.text.customer,
    border: nativeTokens.color.border.customer,
    notification: nativeTokens.color.feedback.danger,
  },
};

function tabIcon(
  testID: string,
  active: TabIconName,
  inactive: TabIconName,
) {
  return ({ color, focused, size }: { color: string; focused: boolean; size: number }) => (
    <Ionicons
      testID={testID}
      name={focused ? active : inactive}
      color={color}
      size={size}
    />
  );
}

const homeIcon = tabIcon("tab-icon-home", "home", "home-outline");
const tournamentsIcon = tabIcon("tab-icon-tournaments", "trophy", "trophy-outline");
const bookingsIcon = tabIcon("tab-icon-bookings", "calendar", "calendar-outline");
const profileIcon = tabIcon("tab-icon-profile", "person", "person-outline");

function HomeScreen({ api, onOpenMyBookings, onOpenProfile }: { api: ApiClient; onOpenMyBookings(): void; onOpenProfile(): void }) {
  const [focusVersion, setFocusVersion] = useState(0);
  const initialFocus = useRef(true);
  useFocusEffect(useCallback(() => {
    if (initialFocus.current) initialFocus.current = false;
    else setFocusVersion((version) => version + 1);
  }, []));
  return (
    <SafeAreaView edges={["top"]} style={styles.screen}>
      <DiscoveryScreen api={api} focusVersion={focusVersion} onOpenMyBookings={onOpenMyBookings} onOpenProfile={onOpenProfile} />
    </SafeAreaView>
  );
}

function BookingsScreen({
  api,
  openBookingId,
  onOpenBookingConsumed,
}: {
  api: ApiClient;
  openBookingId?: string;
  onOpenBookingConsumed(): void;
}) {
  const [focusVersion, setFocusVersion] = useState(0);
  const initialFocus = useRef(true);
  useFocusEffect(useCallback(() => {
    if (initialFocus.current) initialFocus.current = false;
    else setFocusVersion((version) => version + 1);
  }, []));
  return (
    <SafeAreaView edges={["top"]} style={styles.screen}>
      <MyBookingsScreen
        api={api}
        focusVersion={focusVersion}
        openBookingId={openBookingId}
        onOpenBookingConsumed={onOpenBookingConsumed}
      />
    </SafeAreaView>
  );
}

function TournamentsTabScreen({ api }: { api: ApiClient }) {
  const [focusVersion, setFocusVersion] = useState(0);
  const initialFocus = useRef(true);
  useFocusEffect(useCallback(() => {
    if (initialFocus.current) initialFocus.current = false;
    else setFocusVersion((version) => version + 1);
  }, []));
  return (
    <SafeAreaView edges={["top"]} style={styles.screen}>
      <TournamentsScreen api={api} focusVersion={focusVersion} />
    </SafeAreaView>
  );
}

type ProfilePage = "profile" | "standing" | "points" | "wallet" | "referrals" | "blockedUsers" | "accountDeletion";

function ProfileTabScreen({
  api,
  profileApi,
  legalApi,
  onLogout,
  onPasswordResetComplete,
  onOpenBooking,
}: {
  api: ApiClient;
  profileApi: CustomerProfileApi;
  legalApi?: Pick<CustomerAuthApi, "getLegalTexts">;
  onLogout(): void | Promise<void>;
  onPasswordResetComplete(): void | Promise<void>;
  onOpenBooking(bookingId: string): void;
}) {
  const [page, setPage] = useState<ProfilePage>("profile");
  if (page === "standing") return <AccountStandingScreen api={api} onBack={() => setPage("profile")} />;
  if (page === "points") return <PointsScreen api={api} onBack={() => setPage("profile")} onOpenBooking={onOpenBooking} />;
  if (page === "wallet") return <WalletScreen api={api} onBack={() => setPage("profile")} onOpenBooking={onOpenBooking} />;
  if (page === "referrals") return <ReferralsScreen api={api} onBack={() => setPage("profile")} />;
  if (page === "blockedUsers") return <BlockedUsersScreen api={api} onBack={() => setPage("profile")} />;
  if (page === "accountDeletion") return <AccountDeletionScreen api={api} onBack={() => setPage("profile")} />;
  return (
    <ProfileScreen
      api={profileApi}
      legalApi={legalApi}
      onLogout={onLogout}
      onPasswordResetComplete={onPasswordResetComplete}
      onOpenStanding={() => setPage("standing")}
      onOpenPoints={() => setPage("points")}
      onOpenWallet={() => setPage("wallet")}
      onOpenReferrals={() => setPage("referrals")}
      onOpenBlockedUsers={() => setPage("blockedUsers")}
      onOpenAccountDeletion={() => setPage("accountDeletion")}
    />
  );
}

export function App({
  config,
  tokenStore,
  refreshAccessToken,
  authApi,
  profileApi: profileApiOverride,
  pushRegistrationOverride,
}: {
  config: ConfigResult;
  tokenStore?: TokenStore;
  refreshAccessToken?: RefreshAccessToken;
  authApi?: CustomerAuthApi;
  profileApi?: CustomerProfileApi;
  pushRegistrationOverride?: PushRegistration;
}) {
  const secureTokens = useMemo(() => tokenStore ?? createSecureTokenStore(), [tokenStore]);
  const customerAuth = useMemo(
    () => config.ok ? (authApi ?? createCustomerAuthApi(config.config, secureTokens)) : undefined,
    [authApi, config, secureTokens],
  );
  const [authenticated, setAuthenticated] = useState<boolean>();
  const [resettingPassword, setResettingPassword] = useState(false);
  const [passwordResetNotice, setPasswordResetNotice] = useState<string>();
  const [pushBookingId, setPushBookingId] = useState<string>();
  const [pushSetupState, setPushSetupState] = useState<PushSetupState>();
  useEffect(() => {
    if (!config.ok) return undefined;
    let active = true;
    void secureTokens.read().then((tokens) => { if (active) setAuthenticated(Boolean(tokens)); });
    return () => { active = false; };
  }, [config, secureTokens]);
  const api = useMemo(
    () => config.ok
      ? createCustomerApiClient(config.config, {
          tokenStore: secureTokens,
          ...(refreshAccessToken ? { refresh: refreshAccessToken } : customerAuth ? { refresh: customerAuth.refresh } : {}),
        })
      : undefined,
    [config, customerAuth, refreshAccessToken, secureTokens],
  );
  const profileApi = useMemo(() => profileApiOverride ?? (api ? createCustomerProfileApi(api) : undefined), [api, profileApiOverride]);
  const pushRegistration = useMemo(
    () => pushRegistrationOverride ?? (api ? createPushRegistration(api, createExpoPushAdapter(), createSecurePushRegistrationStore()) : undefined),
    [api, pushRegistrationOverride],
  );
  const openBookingFromNotification = useCallback((bookingId: string) => {
    setPushBookingId(bookingId);
    if (navigationRef.isReady()) navigationRef.navigate("bookings");
  }, []);
  useEffect(() => {
    if (!authenticated || !pushRegistration) return undefined;
    void pushRegistration.start(openBookingFromNotification, setPushSetupState).then(setPushSetupState);
    return () => pushRegistration.stop();
  }, [authenticated, openBookingFromNotification, pushRegistration]);

  const finishPasswordReset = async () => {
    // The access token remains valid briefly after reset, so revoke this phone's push device before clearing tokens.
    // A post-reset cleanup failure must never report the successful password reset as failed.
    try { await pushRegistration?.revoke(); } catch { /* Local sign-out still completes while offline. */ }
    try { await secureTokens.clear(); } catch { /* The server-side reset still succeeded; never report it as failed. */ }
    setPushSetupState(undefined);
    setAuthenticated(false);
    setResettingPassword(false);
    setPasswordResetNotice(t.profile.passwordReset.completed);
  };

  if (!config.ok || !api) {
    return (
      <SafeAreaProvider>
        <SafeAreaView style={styles.screen}>
          <Text accessibilityRole="alert">{`${t.configMissing} ${config.ok ? "" : config.missing.join(", ")}`}</Text>
          <StatusBar style="auto" />
        </SafeAreaView>
      </SafeAreaProvider>
    );
  }

  const activeProfileApi = profileApi ?? createCustomerProfileApi(api);

  if (authenticated === undefined) {
    return <SafeAreaProvider><SafeAreaView style={styles.screen}><Text>{t.loading}</Text></SafeAreaView></SafeAreaProvider>;
  }

  if (!authenticated && customerAuth) {
    if (resettingPassword) {
      return (
        <SafeAreaProvider>
          <PasswordResetFlow
            api={activeProfileApi}
            onCancel={() => setResettingPassword(false)}
            onComplete={finishPasswordReset}
          />
          <StatusBar style="auto" />
        </SafeAreaProvider>
      );
    }
    return (
      <SafeAreaProvider>
        <AuthFlow
          api={customerAuth}
          tokenStore={secureTokens}
          notice={passwordResetNotice}
          onAuthenticated={() => { setPasswordResetNotice(undefined); setAuthenticated(true); }}
          onForgotPassword={() => { setPasswordResetNotice(undefined); setResettingPassword(true); }}
        />
        <StatusBar style="auto" />
      </SafeAreaProvider>
    );
  }

  const logout = async () => {
    try {
      await pushRegistration?.revoke();
    } catch {
      // Logging out locally must not depend on reaching the device-token endpoint.
    }
    await customerAuth?.logout();
    setPushSetupState(undefined);
    setAuthenticated(false);
  };

  // No notice when this build cannot offer push ("unsupported"): the Notifications page is the fallback, with no
  // banner (PO decision 10 Oct 2026, E7-43).
  const pushMessage = pushSetupState === "denied"
    ? t.notifications.pushDenied
    : pushSetupState === "failed"
      ? t.notifications.pushFailed
      : undefined;

  return (
    <SafeAreaProvider>
      <View style={styles.root}>
        {pushMessage ? (
          <SafeAreaView edges={["top"]} style={styles.pushNoticeSafeArea} testID="push-setup-notice">
            <Text accessibilityRole="alert" style={styles.pushNotice}>{pushMessage}</Text>
          </SafeAreaView>
        ) : null}
        <NavigationContainer
          ref={navigationRef}
          theme={navigationTheme}
          onReady={() => { if (pushBookingId) navigationRef.navigate("bookings"); }}
        >
          <Tab.Navigator
            screenOptions={{
              headerShown: false,
              tabBarActiveTintColor: nativeTokens.color.brand.primary,
              tabBarInactiveTintColor: nativeTokens.color.text.subtle,
              tabBarStyle: styles.tabBar,
              tabBarLabelStyle: styles.tabLabel,
            }}
          >
            <Tab.Screen
              name="home"
              options={{
                tabBarIcon: homeIcon,
                tabBarLabel: t.tabs.home,
                title: t.tabs.home,
              }}
            >
              {() => <HomeScreen api={api} onOpenMyBookings={() => navigationRef.navigate("bookings")} onOpenProfile={() => navigationRef.navigate("profile")} />}
            </Tab.Screen>
            <Tab.Screen
              name="tournaments"
              options={{
                tabBarIcon: tournamentsIcon,
                tabBarLabel: t.tabs.tournaments,
                title: t.tabs.tournaments,
              }}
            >
              {() => <TournamentsTabScreen api={api} />}
            </Tab.Screen>
            <Tab.Screen
              name="bookings"
              options={{
                tabBarIcon: bookingsIcon,
                tabBarLabel: t.tabs.bookings,
                title: t.tabs.bookings,
              }}
            >
              {() => (
                <BookingsScreen
                  api={api}
                  openBookingId={pushBookingId}
                  onOpenBookingConsumed={() => setPushBookingId(undefined)}
                />
              )}
            </Tab.Screen>
            <Tab.Screen
              name="profile"
              options={{
                tabBarIcon: profileIcon,
                tabBarLabel: t.tabs.profile,
                title: t.tabs.profile,
              }}
            >
              {() => (
                <SafeAreaView edges={["top"]} style={styles.screen}>
                  <ProfileTabScreen
                    api={api}
                    profileApi={activeProfileApi}
                    legalApi={typeof customerAuth?.getLegalTexts === "function" ? customerAuth : undefined}
                    onLogout={logout}
                    onPasswordResetComplete={finishPasswordReset}
                    onOpenBooking={(bookingId) => {
                      setPushBookingId(bookingId);
                      navigationRef.navigate("bookings");
                    }}
                  />
                </SafeAreaView>
              )}
            </Tab.Screen>
          </Tab.Navigator>
        </NavigationContainer>
        <StatusBar style="auto" />
      </View>
    </SafeAreaProvider>
  );
}

const styles = StyleSheet.create({
  root: {
    flex: 1,
    backgroundColor: nativeTokens.color.surface.canvas,
  },
  screen: {
    flex: 1,
    backgroundColor: nativeTokens.color.surface.raised,
  },
  tabBar: {
    backgroundColor: nativeTokens.color.surface.raised,
    borderTopColor: nativeTokens.color.border.subtle,
    borderTopWidth: nativeTokens.spacing.hairline,
    height: 74,
    paddingBottom: nativeTokens.spacing.md,
    paddingTop: nativeTokens.spacing.md,
  },
  tabLabel: {
    fontSize: nativeTokens.typography.fontSize.caption,
    fontWeight: nativeTokens.typography.fontWeight.bold,
    marginTop: nativeTokens.spacing.xs,
  },
  pushNotice: {
    color: nativeTokens.color.text.customer,
    paddingHorizontal: nativeTokens.spacing["4xl"],
    paddingVertical: nativeTokens.spacing.md,
  },
  pushNoticeSafeArea: {
    backgroundColor: nativeTokens.color.feedback.warningSurface,
  },
});
