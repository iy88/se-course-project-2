let pending = 0;
const observers = new Set<() => void>();

export function writesPending() {
  return pending > 0;
}

export function observeWrites(observer: () => void) {
  observers.add(observer);
  return () => {
    observers.delete(observer);
  };
}

export function beginWrite() {
  pending++;
  observers.forEach((notify) => notify());
  return () => {
    pending--;
    observers.forEach((notify) => notify());
  };
}
