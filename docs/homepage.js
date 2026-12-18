async function showRelease() {
  const release = document.getElementById("release");
  if (!release) return;
  let data;
  try {
    const response = await fetch("./version.json", { cache: "no-cache" });
    if (!response.ok) return;
    data = await response.json();
  } catch {
    return;
  }

  if (typeof data?.versionName !== "string" || !data.versionName.trim()) return;
  const version = data.versionName.trim();
  document.getElementById("ver").textContent = version;

  const notes = document.getElementById("notes");
  if (typeof data.releaseNotes === "string") {
    for (const line of data.releaseNotes.split(/\r?\n/)) {
      const note = line.replace(/^\s*\d+(?:\.(?!\d)|[、．)])\s*/, "").trim();
      if (!note) continue;
      const item = document.createElement("li");
      item.textContent = note;
      notes.appendChild(item);
    }
  }
  notes.hidden = notes.childElementCount === 0;
  release.hidden = notes.hidden;

  const heroVersion = document.getElementById("hero-ver");
  if (heroVersion) {
    heroVersion.textContent = "v" + version;
    heroVersion.hidden = false;
  }
  showDownloads(version);
}

// 只链接已发布且版本匹配的安装包。接口不可用时，保留 HTML 中的 Releases 入口。
async function showDownloads(expectedVersion) {
  try {
    const response = await fetch("https://api.github.com/repos/nihaina/SubtitleEditforAndroid/releases/latest", {
      signal: AbortSignal.timeout(8000),
    });
    if (!response.ok) return;
    const release = await response.json();
    const version = release.tag_name.replace(/^v/i, "");
    if (version !== expectedVersion || !Array.isArray(release.assets)) return;
    const prefix = "https://github.com/nihaina/SubtitleEditforAndroid/releases/download/" + release.tag_name + "/";
    for (const [id, suffix, label] of [
      ["standard-apk", "", "下载普通版"],
      ["qnn-apk", "-qnn", "下载 QNN 版"],
    ]) {
      const name = "TsumugiSub-release-" + version + "-arm64-v8a" + suffix + ".apk";
      const file = release.assets.find(asset => asset.name === name && asset.browser_download_url === prefix + name);
      if (!file) continue;
      const link = document.getElementById(id);
      link.href = file.browser_download_url;
      const size = file.size > 0 ? " · " + (file.size / 1048576).toFixed(1) + " MiB" : "";
      link.textContent = label + size;
    }
    const date = new Date(release.published_at);
    if (release.published_at && Number.isFinite(date.getTime())) {
      document.getElementById("published").textContent = "v" + version + " 发布于 " + date.toLocaleDateString("zh-CN");
    }
  } catch {
    // 离线、请求超时或 GitHub 限流时仍可手动选择安装包。
  }
}

function setupGallery() {
  const shots = document.querySelector(".feature-shots");
  const nav = document.querySelector(".gallery-nav");
  const [prev, next] = nav.querySelectorAll("button");
  const update = () => {
    prev.disabled = shots.scrollLeft <= 1;
    next.disabled = shots.scrollLeft + shots.clientWidth >= shots.scrollWidth - 1;
  };
  function move(direction) {
    const width = shots.children[1].offsetLeft - shots.children[0].offsetLeft;
    shots.scrollBy({ left: direction * width, behavior: matchMedia("(prefers-reduced-motion: reduce)").matches ? "instant" : "smooth" });
  }
  prev.addEventListener("click", () => move(-1));
  next.addEventListener("click", () => move(1));
  shots.addEventListener("scroll", update);
  window.addEventListener("resize", update);
  nav.hidden = false;
  update();
}

function setupReveal() {
  if (window.matchMedia("(prefers-reduced-motion: reduce)").matches) return;
  if (!("IntersectionObserver" in window)) return;

  const groups = [
    [".shots .phone", "wipe"],
    [".option", "fade"],
    [".guide", "steps"],
  ];
  // 被裁剪掉的元素会被判定为“不可见”，永远等不到触发，
  // 所以截图用外层的 figure 来观察，显现的仍然是截图本身。
  const revealed = new Map();
  for (const [selector, kind] of groups) {
    for (const element of document.querySelectorAll(selector)) {
      element.dataset.reveal = kind;
      revealed.set(kind === "wipe" ? element.closest(".shot") || element : element, element);
    }
  }

  document.documentElement.classList.add("motion");
  const observer = new IntersectionObserver((entries) => {
    let order = 0;
    for (const entry of entries) {
      if (!entry.isIntersecting) continue;
      const element = revealed.get(entry.target);
      element.style.setProperty("--d", Math.min(order, 4) * 90 + "ms");
      element.classList.add("is-in");
      observer.unobserve(entry.target);
      order += 1;
    }
  }, { threshold: 0.15, rootMargin: "0px 0px -6% 0px" });
  revealed.forEach((_, trigger) => observer.observe(trigger));
}

function setupLightbox() {
  const dialog = document.getElementById("shot-lightbox");
  if (!dialog || typeof dialog.showModal !== "function") return;

  const img = dialog.querySelector("[data-lightbox-img]");
  const title = document.getElementById("shot-lightbox-title");
  const closeButton = dialog.querySelector("[data-lightbox-close]");
  if (!img || !title || !closeButton) return;

  const close = () => {
    if (dialog.open) dialog.close();
  };

  for (const link of document.querySelectorAll("a.phone")) {
    link.addEventListener("click", (event) => {
      if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
      const thumb = link.querySelector("img");
      if (!thumb) return;
      event.preventDefault();
      img.src = link.getAttribute("href") || thumb.currentSrc || thumb.src;
      img.alt = thumb.alt || "";
      const heading = link.closest(".shot")?.querySelector("figcaption h3");
      title.textContent = heading ? heading.textContent : (thumb.alt || "截图预览");
      dialog.showModal();
    });
  }

  closeButton.addEventListener("click", close);
  dialog.addEventListener("click", (event) => {
    if (event.target === dialog) close();
  });
  dialog.addEventListener("close", () => {
    img.removeAttribute("src");
  });
}

function openMigration() {
  if (location.hash === "#migration") document.getElementById("migration").open = true;
}

document.querySelector('a[href="#migration"]').addEventListener("click", () => {
  document.getElementById("migration").open = true;
});
window.addEventListener("hashchange", openMigration);
openMigration();
setupGallery();
setupReveal();
setupLightbox();
showRelease();
