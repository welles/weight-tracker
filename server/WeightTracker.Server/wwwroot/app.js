window.wt = {
  /** Copies the text behind a URL (a device's setup JSON) to the clipboard. */
  async copyFromUrl(url) {
    try {
      const response = await fetch(url, { cache: "no-store" });
      if (!response.ok) return false;
      await navigator.clipboard.writeText(await response.text());
      return true;
    } catch { return false; }
  },
};
