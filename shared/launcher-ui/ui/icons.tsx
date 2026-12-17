import { Canvas, token, View } from "nsh";
import { brandArt, iconArt, type IconName } from "./icon-art";
import { Dot, KitText } from "./kit";

export type { IconName } from "./icon-art";

export function Icon(props: { name: IconName; color?: string; size?: number }) {
  return (
    <Canvas
      class="shrink-0"
      importantForAccessibility="no"
      style={{ pointerEvents: "none", width: props.size ?? 16, height: props.size ?? 16 }}
      draw={(context, { width }) => {
        const art = iconArt[props.name];
        const scale = width / art.viewport;
        context.scale(scale, scale);
        if (art.offsetY !== undefined) context.translate(0, art.offsetY);
        context.fillStyle = props.color ?? token("foreground");
        for (const { path, rule } of art.layers) context.fill(path, rule);
      }}
    />
  );
}

export function PeopleIcon(props: { size?: number }) {
  return <Icon name="people" size={props.size ?? 16} color={token("primary")} />;
}

export function BrandMark(props: { size?: number }) {
  return (
    <Canvas
      class="shrink-0"
      importantForAccessibility="no"
      style={{ pointerEvents: "none", width: props.size ?? 40, height: props.size ?? 40 }}
      draw={(context, { width }) => {
        const scale = width / brandArt.viewport;
        context.scale(scale, scale);
        context.translate(brandArt.offset, brandArt.offset);
        context.lineWidth = brandArt.ringWidth;
        context.lineCap = "butt";
        context.lineJoin = "miter";
        context.strokeStyle = brandArt.ringColor;
        context.stroke(brandArt.ring);
        context.fillStyle = brandArt.ringColor;
        context.fill(brandArt.diamonds);
        context.fillStyle = brandArt.iiColor;
        context.fill(brandArt.ii);
      }}
    />
  );
}

export function LauncherWordmark(props: { label: string; class?: string }) {
  return (
    <View
      accessible
      accessibilityLabel={props.label}
      class={`h-12 min-w-10 flex-row flex-wrap content-start items-center gap-x-2.5 overflow-hidden ${props.class ?? ""}`}
    >
      <View class="h-12 shrink-0 justify-center">
        <BrandMark />
      </View>
      <View class="h-12 shrink-0 justify-center" importantForAccessibility="no-hide-descendants">
        <KitText variant="brand" lines={1} style={{ textTransform: "uppercase" }}>{props.label}</KitText>
      </View>
    </View>
  );
}

export function AttentionDot() {
  return <Dot tone="warning" class="absolute left-full top-0 ml-0.5" />;
}
