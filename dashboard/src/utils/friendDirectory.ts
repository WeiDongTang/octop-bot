/** Pure helpers for the friends tab: alphabetical sections and invite links. */

// The first character of each pinyin initial in the zh pinyin collation; a Chinese name
// sorts after the boundary of its initial and before the next one.
const PINYIN_BOUNDARIES: Array<[string, string]> = [
  ["A", "阿"],
  ["B", "八"],
  ["C", "嚓"],
  ["D", "哒"],
  ["E", "妸"],
  ["F", "发"],
  ["G", "旮"],
  ["H", "哈"],
  ["J", "讥"],
  ["K", "咔"],
  ["L", "垃"],
  ["M", "妈"],
  ["N", "拏"],
  ["O", "噢"],
  ["P", "妑"],
  ["Q", "七"],
  ["R", "呥"],
  ["S", "仨"],
  ["T", "他"],
  ["W", "屲"],
  ["X", "夕"],
  ["Y", "丫"],
  ["Z", "帀"],
];

const collator = new Intl.Collator("zh-Hans-CN-u-co-pinyin", {
  sensitivity: "base",
});

/** "A"–"Z" for Latin letters and Chinese characters (by pinyin), "#" otherwise. */
export function initialOf(name: string): string {
  const first = name.trim().charAt(0);
  if (/[a-z]/i.test(first)) return first.toUpperCase();
  if (!/[㐀-鿿]/.test(first)) return "#";
  let letter = "#";
  for (const [initial, boundary] of PINYIN_BOUNDARIES) {
    if (collator.compare(first, boundary) >= 0) letter = initial;
    else break;
  }
  return letter;
}

export function sortByName<T>(items: T[], name: (item: T) => string): T[] {
  return [...items].sort((a, b) => collator.compare(name(a), name(b)));
}

/** Friends in sections "A"…"Z", then "#", each sorted by name. */
export function groupByInitial<T>(
  items: T[],
  name: (item: T) => string,
): Array<{ letter: string; items: T[] }> {
  const groups = new Map<string, T[]>();
  for (const item of sortByName(items, name)) {
    const letter = initialOf(name(item));
    groups.set(letter, [...(groups.get(letter) ?? []), item]);
  }
  return [...groups.entries()]
    .sort(([a], [b]) =>
      a === "#" ? 1 : b === "#" ? -1 : a < b ? -1 : a > b ? 1 : 0,
    )
    .map(([letter, list]) => ({ letter, items: list }));
}

/** The friend chat's emoji panel; the same list on iOS, Android and the web. */
export const FRIEND_EMOJI: string[] = `
😀 😃 😄 😁 😆 😅 🤣 😂 🙂 😉 😊 😇 🥰 😍 🤩 😘 😋 😛 😜 🤪 😝 🤗 🤭 🤫 🤔 🤐 😐 😑 😶 😏 😒 🙄
😬 😌 😔 😪 😴 😷 🤒 🤕 🤢 🤮 🥵 🥶 😵 🤯 🥳 😎 🤓 🧐 😕 😟 🙁 😮 😲 😳 🥺 😦 😨 😰 😥 😢 😭 😱
😖 😣 😞 😓 😩 😫 🥱 😤 😡 😠 🤬 😈 💀 💩 🤡 👻 👍 👎 👌 ✌️ 🤞 🤟 🤘 🤙 👈 👉 👆 👇 ☝️ ✋ 👋 🙌
👏 🤝 🙏 💪 ❤️ 🧡 💛 💚 💙 💜 🖤 💔 💯 💢 💥 💤 💦 🔥 ✨ 🎉 🎁 🎂 🌹 🌈 ☀️ 🌙 ⭐ ☕ 🍺 🍻 🍉 🐶 🐱 🐷 🐼
`
  .trim()
  .split(/\s+/);

const LINK_PATTERNS = [
  /^lynxce:\/\/friend\/([A-Za-z0-9_-]{6,64})(?:[/?#]|$)/,
  /^https:\/\/download\.lynxce\.cn\/f\/([A-Za-z0-9_-]{6,64})(?:[/?#]|$)/,
];

/** The Lynxce user id in a friend invite link or QR text, or null. */
export function parseFriendLink(text: string): string | null {
  const value = text.trim();
  for (const pattern of LINK_PATTERNS) {
    const match = pattern.exec(value);
    if (match) return match[1];
  }
  return null;
}
