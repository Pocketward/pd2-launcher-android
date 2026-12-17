import { pixelRatio, signal } from "nsh";
import type { Bounds, ViewStyle } from "nsh";

export function composeCenteredContentTranslation(containerHeight: number, content: Bounds, density: number): number {
  // Compose rounds the center offset inside an already placed container.
  // Native Shell rounds the sum of the container origin and center offset.
  const height = Math.round(containerHeight * density);
  const contentHeight = Math.round(content.size.height * density);
  const contentTop = Math.round(content.origin.y * density);
  return (Math.round((height - contentHeight) / 2) - contentTop) / density;
}

export function usePixelCenteredContent() {
  const height = signal<number>();
  const content = signal<Bounds>();
  return {
    containerLayout: ({ bounds }: { bounds: Bounds }) => height.set(bounds.size.height),
    contentLayout: ({ bounds }: { bounds: Bounds }) => content.set(bounds),
    style(): ViewStyle | undefined {
      const containerHeight = height();
      const contentBounds = content();
      if (containerHeight === undefined || !contentBounds) return undefined;
      const translateY = composeCenteredContentTranslation(containerHeight, contentBounds, pixelRatio());
      return translateY ? { transform: [{ translateY }] } : undefined;
    },
  };
}
