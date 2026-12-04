-- ADR-062: search reads Arabic as a reader does.
--
-- Names are stored as people write them, often with vowel marks:
-- "اختبار عَمّر قبل البناء". A person searching types "عمر", and lower(...) LIKE
-- did not find it. edrak_fold(text) folds a text for comparison by the same
-- rules, in the same order, as com.isc.edrak.common.ArabicFold and the
-- console's console/src/core/search.js:
--
--   1. Arabic vowel marks, shadda, sukun, superscript alef, Quranic marks and
--      tatweel removed (U+0610-061A, U+064B-065F, U+0670, U+06D6-06DC,
--      U+06DF-06E8, U+06EA-06ED, U+0640);
--   2. أ إ آ ٱ -> ا, ى -> ي, ئ -> ي, ة -> ه, ؤ -> و;
--   3. Arabic-Indic digits ٠-٩ and ۰-۹ -> 0-9;
--   4. Latin accents removed (NFD, drop U+0300-036F, NFC) - after the Arabic
--      steps, because NFD would split آ into ا and a madda;
--   5. lower case, runs of white space made one space, ends trimmed.
--
-- Only the comparison is folded; nothing stored changes. NULL folds to '' so a
-- missing field never matches a word and never makes "every word is found"
-- unknown. The letters are written as U& escapes so the right-to-left text
-- cannot reorder in an editor.
CREATE FUNCTION edrak_fold(input TEXT) RETURNS TEXT
    LANGUAGE sql IMMUTABLE PARALLEL SAFE
AS $$
SELECT btrim(regexp_replace(lower(
           normalize(regexp_replace(normalize(
               translate(
                   regexp_replace(coalesce(input, ''),
                       '[ؐ-ًؚ-ٰٟۖ-ۜ۟-۪ۨ-ۭـ]', '', 'g'),
                   U&'\0623\0625\0622\0671\0649\0626\0629\0624\0660\0661\0662\0663\0664\0665\0666\0667\0668\0669\06F0\06F1\06F2\06F3\06F4\06F5\06F6\06F7\06F8\06F9',
                   U&'\0627\0627\0627\0627\064A\064A\0647\0648' || '01234567890123456789'),
               NFD), '[̀-ͯ]', '', 'g'), NFC)),
       '\s+', ' ', 'g'), ' ')
$$;

COMMENT ON FUNCTION edrak_fold(TEXT) IS
    'Text folded for comparison as a reader reads it (ADR-062); same rules as ArabicFold.java and console search.js.';
