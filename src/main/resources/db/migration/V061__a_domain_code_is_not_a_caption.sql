-- A caption stored where a domain code belongs.
--
-- Until 5 October 2026 ExperienceCycleCommissioner.domainsOf returned the
-- journey's `area`, which is the experience's domains joined with ", " for a
-- person to read. So the domain_code written on an acquisition request was a
-- caption. For a one-domain experience the caption and the code are the same
-- string and everything worked; for a two-domain one the request was filed
-- under "merchant, fmcg-distribution", which is not a domain, matches no
-- authority grant (AuthorityAssignment.covers is an exact match or the
-- wildcard), and therefore can never acquire an addressee however many SUPPLY
-- grants a validator makes.
--
-- The code is fixed. These rows are not, and they are the rows that matter:
-- on staging 14 of 28 open requests were filed under that caption, so half the
-- factory's standing questions were permanently unanswerable while reporting
-- themselves merely unaddressed.
--
-- The repair takes the FIRST code out of the caption, because that is what the
-- fixed code now records for a multi-domain experience and because the first
-- domain is the one the experience is principally filed under. Only rows whose
-- domain_code contains a comma are touched: a comma cannot occur in a domain
-- code (knowledge_domain.code is a single identifier), so its presence is
-- proof the value is a caption and not a code.
--
-- Not touched: rows whose single value is wrong for any other reason. There is
-- no way to tell a mistaken-but-valid code from a correct one, and guessing
-- would be the same class of error as the one being repaired.

update acquisition_request
   set domain_code = btrim(split_part(domain_code, ',', 1))
 where domain_code like '%,%'
   and btrim(split_part(domain_code, ',', 1)) <> ''
   and exists (select 1 from knowledge_domain d
                where d.code = btrim(split_part(acquisition_request.domain_code, ',', 1)));
