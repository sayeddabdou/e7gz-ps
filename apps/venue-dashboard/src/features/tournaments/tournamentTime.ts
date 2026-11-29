export function clockOffsetFrom(serverTime: string, deviceNowMs: number): number {
  return Date.parse(serverTime) - deviceNowMs;
}

export function approvalSecondsRemaining(
  approvalExpiresAt: string | null,
  clockOffsetMs: number,
  deviceNowMs: number,
): number {
  if (!approvalExpiresAt) return 0;
  return Math.max(0, Math.ceil((Date.parse(approvalExpiresAt) - (deviceNowMs + clockOffsetMs)) / 1_000));
}
