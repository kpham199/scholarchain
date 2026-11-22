# Phase 6 prompt (verbatim)

The human's Phase 6 prompt, as pasted into the orchestrator session at 2026-11-21T13:32:41Z UTC. Filed by the orchestrator on 2026-11-22; extracted mechanically from the session transcript (5e811d18-1009-4671-9ed3-3b37f080a0a9.jsonl, first user message containing "Use the spark-engineer agent to implement"). Nothing below the rule was edited.

---



<pasted_content id="eafd">
Use the spark-engineer agent to implement the ScholarChain Spark collaboration-analysis pipeline under modules/spark/**.

Inputs (locate them in the repository and report the exact paths and schema versions you used; do not guess):
- Phase 5 accepted researcher and work entity links, including the accepted-links export.
- Phase 4 Hadoop author-paper records and coauthor pair candidates.
- Phase 3 domain contracts. Do not change them; if one is insufficient, report BLOCKED-ON domain-engineer.

Required jobs:

1. Canonical researcher and authorship builder
- Build canonical Researcher, Work, AUTHORED, Topic, Institution, and Venue tables from accepted links plus Hadoop author-paper outputs.
- Preserve unresolved and conflict author mentions without forcing a merge.
- Validate that every canonical authorship edge points to existing nodes; count and report violations.

2. Temporal weighted coauthorship graph builder
- Map Hadoop pair candidates onto canonical researcher IDs.
- Drop self-pairs created by identity resolution and count them.
- Canonicalize pair order; aggregate duplicate pairs.
- Store jointPublicationCount, firstCollaborationYear, lastCollaborationYear, and supporting work IDs or a stable pointer.
- Support configurable year windows from configuration, not hardcoded values.

3. Collaboration breadth and team-size statistics, per researcher and window
- P_r, C_r, T_r, A_r, M_r, W_r, and the work IDs responsible for M_r.
- Keep every component visible. No single opaque score.

4. Connected components
- Component ID and size per researcher; fraction in the largest component; singleton count.

5. Connectivity and path support
- Scalable shortest-path support for selected researcher pairs with bounded path evidence.
- Never collect the graph on the driver or compute all-pairs shortest paths.

6. Communities
- One documented algorithm suited to the Spark stack (e.g., label propagation); store membership, community size, and cross-community edges.

7. Bridge analysis
- At least one documented bridge measure (e.g., cross-community degree or participation coefficient, or documented approximate betweenness).
- Record parameters, approximation strategy, and limitations.

8. K-core or equivalent
- Coreness, tested on small hand-checkable graphs.

9. Temporal analysis
- Recompute selected metrics across configured windows; state any inclusion-rule differences between windows.

10. Semantic-context preparation
- Researcher, community, and path summaries generated only from computed data and source records.

11. Export
- Partitioned Parquet for nodes, edges, metrics, communities, components, path evidence, and summaries; load manifests for Neptune, DynamoDB, S3 Vectors, and ordinary S3.

Operational requirements:
- Document partitioning and shuffle boundaries; avoid driver collection; checkpoint iterative algorithms; emit counts and invariant failures; make each run reproducible from a run manifest.
- Configuration for windows, algorithm parameters, and paths comes from the Phase 3 configuration loader.

Verification and reporting honesty:
- Run sbt check and a local Spark integration test on small hand-checkable fixtures covering degree, weighted degree, components, paths, communities, bridges, and k-core.
- A bounded EMR Spark run is a separate step: do NOT claim it ran. If it was not run, say so under MANUAL ACTION REQUIRED.
- Report only commands you actually ran and observed, in the required report format.
- Report stage DAG notes, partition counts, graph counts, component and community counts, metric distributions, path-test results, windows, rejected integrity violations, and output paths.
</pasted_content id="eafd">
