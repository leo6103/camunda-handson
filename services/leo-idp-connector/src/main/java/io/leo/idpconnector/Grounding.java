package io.leo.idpconnector;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;

/** Checks that a quote the model gives really is in the document (the model must not invent evidence). */
public final class Grounding {
  private Grounding() {}

  public record Result(boolean grounded, Integer page) {}

  /**
   * @return null when nothing can be checked; otherwise grounded true with the page the quote was found on
   *     (the stated page first, then any other page), or grounded false.
   */
  public static Result check(String quote, Integer statedPage, List<String> pages) {
    if (quote == null || quote.isBlank() || pages == null || pages.stream().allMatch(String::isBlank)) return null;
    String q = normalize(quote);
    if (q.isEmpty()) return null;
    if (statedPage != null && statedPage >= 1 && statedPage <= pages.size() && normalize(pages.get(statedPage - 1)).contains(q))
      return new Result(true, statedPage);
    for (int i = 0; i < pages.size(); i++)
      if (normalize(pages.get(i)).contains(q)) return new Result(true, i + 1);
    return new Result(false, statedPage);
  }

  /**
   * Lower case, accents folded, every run of non letters/digits becomes one space. Vietnamese đ/Đ is a letter of its
   * own (it has no decomposition), so it is mapped by hand; without that "đơn" would never match "don".
   */
  static String normalize(String s) {
    String folded = Normalizer.normalize(s.replace('đ', 'd').replace('Đ', 'D'), Normalizer.Form.NFKD).replaceAll("\\p{M}+", "");
    return folded.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
  }
}
