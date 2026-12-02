import { describe, expect, it } from "vitest";

import { groupByInitial, initialOf, parseFriendLink } from "./friendDirectory";

describe("friend directory", () => {
  it("sorts Chinese names under their pinyin initial", () => {
    expect(
      ["阿杰", "陈晨", "林晓", "王芳", "赵磊", "Bob", "1x"].map(initialOf),
    ).toEqual(["A", "C", "L", "W", "Z", "B", "#"]);
    expect(
      groupByInitial(["赵磊", "阿杰", "Bob", "林晓", "1x"], (n) => n).map(
        (g) => g.letter,
      ),
    ).toEqual(["A", "B", "L", "Z", "#"]);
  });

  it("reads only Lynxce friend links", () => {
    expect(
      parseFriendLink("https://download.lynxce.cn/f/cmabc123xyz?n=Lin"),
    ).toBe("cmabc123xyz");
    expect(parseFriendLink(" lynxce://friend/cm123456 ")).toBe("cm123456");
    expect(parseFriendLink("https://evil.example/f/cm123456")).toBeNull();
    expect(
      parseFriendLink("https://download.lynxce.cn.evil.example/f/cm123456"),
    ).toBeNull();
    expect(parseFriendLink("lynxce://friend/../x")).toBeNull();
  });
});
