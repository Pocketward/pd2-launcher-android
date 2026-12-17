import { effect, host, keymap, platform, Text, View } from "nsh";
import { BackHandler } from "nsh/mobile";
import type { LauncherHost } from "./contract";
import { GamepadStatus } from "./gamepad-status";
import { LauncherDialog, LauncherScreen } from "./screen";
import { createScreenStore, type ScreenStore } from "./screen-store";
import { TypographyProvider } from "./ui/kit";
import { useControllerStrokeTheme } from "./ui/theme";

export function LauncherApp(props: {
  connectGamepad?: (host: LauncherHost, store: ScreenStore) => (() => string | undefined) | undefined;
}) {
  if (!platform.desktop) useControllerStrokeTheme();
  const store = createScreenStore(host);
  effect(store.connect);
  BackHandler.on("press", store.back);
  if (platform.desktop) {
    keymap.bind("escape", store.back, { when: "always" });
  }
  const gamepadStatus = props.connectGamepad?.(host, store);
  const screen = () => store.current() ? [store.current()!] : [];
  const dialogs = () => store.current()?.dialog ? [store.current()!] : [];
  return (
    <TypographyProvider viewport={() => store.current()?.viewport}>
      <GamepadStatus.Provider value={gamepadStatus}>
        <View class="min-h-0 flex-1 bg-background">
          <If when={!store.current() && store.problem() === "load"}>
            <View class="flex-1 items-center justify-center">
              <Text role="alert" accessibilityLiveRegion="assertive" class="text-base text-destructive">Could not load the launcher.</Text>
            </View>
          </If>
          <Each of={screen()} key={screen => screen.id}>
            {current => <LauncherScreen screen={current()} store={store} />}
          </Each>
          <Each of={dialogs()} key={screen => `${screen.id}:${screen.dialog?.id}`}>
            {current => <LauncherDialog screen={current()} dialog={current().dialog!} store={store} />}
          </Each>
        </View>
      </GamepadStatus.Provider>
    </TypographyProvider>
  );
}
