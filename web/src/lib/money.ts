export function formatPaisa(paisa: number): string {
  return new Intl.NumberFormat("en-BD", {
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  }).format(paisa / 100);
}

export function paisaToTakaInput(paisa: number): string {
  return (paisa / 100).toFixed(2);
}

export function takaInputToPaisa(value: FormDataEntryValue | null): number {
  if (value === null || value === "") return 0;
  const taka = typeof value === "string" ? Number(value) : Number.NaN;
  const paisa = Math.round(taka * 100);
  if (!Number.isFinite(taka) || taka < 0 || !Number.isSafeInteger(paisa)) {
    throw new Error("Enter a valid non-negative amount in taka.");
  }
  return paisa;
}
