function retry() {
  window.location.reload();
}
window.addEventListener("online", retry, { once: true });
document.querySelector("button").addEventListener("click", retry);
