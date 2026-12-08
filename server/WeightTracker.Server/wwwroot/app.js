// Copy buttons (data-wt-copy="<url>"): the text behind the URL (a device's setup JSON) goes to the clipboard. Handled
// here in the click itself, not through Blazor: after a round trip to the server Safari no longer counts it as the
// user's gesture and refuses. The ClipboardItem takes the download as a promise for the same reason.
document.addEventListener("click", (event) => {
  const button = event.target.closest?.("[data-wt-copy]");
  if (!button) return;
  const label = button.querySelector(".wt-copy-label");
  const text = fetch(button.dataset.wtCopy, { cache: "no-store" }).then(async (response) => {
    if (!response.ok) throw new Error(`HTTP ${response.status}`);
    return new Blob([await response.text()], { type: "text/plain" });
  });
  navigator.clipboard.write([new ClipboardItem({ "text/plain": text })]).then(
    () => { if (label) label.textContent = "Kopiert"; },
    () => { if (label) label.textContent = "Kopieren fehlgeschlagen"; });
});
