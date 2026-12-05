function pictureLocation(locator) {
  if (locator.page != null) return `第 ${locator.page} 页`;
  if (locator.slide != null) return `第 ${locator.slide} 张幻灯片`;
  if (locator.sheet) return [locator.sheet, locator.row && `第 ${locator.row} 行`].filter(Boolean).join(' · ');
  return locator.path === 'file' ? '独立图片' : locator.path;
}

export function Picture({ image, references }) {
  const location = pictureLocation(image.locator);
  return (
    <figure className="source-image">
      <a href={image.url} target="_blank" rel="noreferrer" aria-label={`打开${location}配图`}>
        <img src={image.url} alt={`${location}配图`} loading="lazy" decoding="async" />
      </a>
      <figcaption>{references?.length ? `${references.join(' / ')} · ` : ''}{location}</figcaption>
    </figure>
  );
}
