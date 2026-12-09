# Changelog

## [1.3.2](https://github.com/dnpm-dip/central-data-node/compare/v1.3.1...v1.3.2) (2026-12-09)


### Bug Fixes

* Adjusted log level of connection problems ([448884c](https://github.com/dnpm-dip/central-data-node/commit/448884cb5f40d422826529fc4e71cace0ade3844))
* DeletionService now also deletes quarter report file. Also adjusted log level for deletion events. ([a03f0b0](https://github.com/dnpm-dip/central-data-node/commit/a03f0b07ac48078165a4d0ae067ec958811588a1))
* No full stacktrace for connection timeouts to BfArM API ([2de7357](https://github.com/dnpm-dip/central-data-node/commit/2de73570b19867db02e8ef9a8fc56630168e03ab))
* reordered execution order in reporting workflow ([cb1bf74](https://github.com/dnpm-dip/central-data-node/commit/cb1bf74fc9bc06eb80be99322d24a50d0ec587be))
* Upload to Bfarm is skipped if unreachable ([fc079fa](https://github.com/dnpm-dip/central-data-node/commit/fc079faa08f3c97d2f7e57deb2aa0941f5b150ad))
* Will no longer try to confirm submissions to sites that are known to be unavailable right now ([66f1f18](https://github.com/dnpm-dip/central-data-node/commit/66f1f1866569a2ad958a86c750447ffeec135a87))

## [1.3.1](https://github.com/dnpm-dip/central-data-node/compare/v1.3.0...v1.3.1) (2026-10-04)


### Bug Fixes

* Deletions are now only queried from compatible DIP sites ([33ccfe2](https://github.com/dnpm-dip/central-data-node/commit/33ccfe22183d1ceaaf490bf7d0c96bc5072c0f64))
* Submissions larger than 16 MB can now be stored. ([2c3d7ae](https://github.com/dnpm-dip/central-data-node/commit/2c3d7ae0f11e08c87aa2e379b582ae8140f4c1f4))

## [1.3.0](https://github.com/dnpm-dip/central-data-node/compare/v1.2.0...v1.3.0) (2026-09-30)


### Features

* Central backups ([#22](https://github.com/dnpm-dip/central-data-node/issues/22)) ([0728b40](https://github.com/dnpm-dip/central-data-node/commit/0728b40a3c318747f984099ffeae58c9b4e8c0f1))

## [1.2.0](https://github.com/dnpm-dip/central-data-node/compare/v1.1.0...v1.2.0) (2026-05-21)


### Features

* Added service for connecting to a mongodb container and storing connectivity reports. Dependency to org.mongodb : mongodb-driver-sync was introduced for this. ([7b08b35](https://github.com/dnpm-dip/central-data-node/commit/7b08b35fb4c7ee41aefe2e13d355b5609b1cb795))
* API version of DIP sites is queried. If below "1.3.0" further communication is rejected. ([7b08b35](https://github.com/dnpm-dip/central-data-node/commit/7b08b35fb4c7ee41aefe2e13d355b5609b1cb795))
* Connectivity to each DIP site is recorded in every report polling and stored. ([7b08b35](https://github.com/dnpm-dip/central-data-node/commit/7b08b35fb4c7ee41aefe2e13d355b5609b1cb795))
* Fetch, test and log dip node version ([#16](https://github.com/dnpm-dip/central-data-node/issues/16)) ([7b08b35](https://github.com/dnpm-dip/central-data-node/commit/7b08b35fb4c7ee41aefe2e13d355b5609b1cb795))


### Bug Fixes

* If a dependency should introduce a config.json file, it will be discarded when building JAR files. Otherwise it would shadow configuration files that should actually be served by our deployment project. ([7b08b35](https://github.com/dnpm-dip/central-data-node/commit/7b08b35fb4c7ee41aefe2e13d355b5609b1cb795))



## [1.1.0](https://github.com/dnpm-dip/central-data-node/compare/v1.0.0...v1.1.0) (2026-05-13)


### Features

* trigger release ([96eb0f5](https://github.com/dnpm-dip/central-data-node/commit/96eb0f535a76a56bf7901699c9be04a2a7eb20c4))

## 1.0.0 (2026-03-30)


### Features

* Adaptation of oncology DTOs and mappings to changed KDK schemata ([9120ef9](https://github.com/dnpm-dip/central-data-node/commit/9120ef9cec49ce248ce0dc7b5bed03d409e5fadf))
* Adaptations of MTB-/RD-mappings; Various bug fixes or improvements to MVHReportingService and DNPMConnectorImpl ([da6646f](https://github.com/dnpm-dip/central-data-node/commit/da6646f1fc53c34d53db436b2978f375783caa74))
* Added hitherto missing field Metadata.localCaseId; Adapted mappings to use new extension methods on PAtientRecord; Adapted default value for RDCase.onsetDate ([40b0187](https://github.com/dnpm-dip/central-data-node/commit/40b0187cb02c83ac5509615337b6dcc05e05269e))
* Added OncologyMolecular and other types to match oncology submission schemata ([738cc27](https://github.com/dnpm-dip/central-data-node/commit/738cc27268e889af582150ac7dc0176255561cc1))
* Added RD DTOs; Corrections/adaptations to MTB DTOs and mappings ([dcd3e54](https://github.com/dnpm-dip/central-data-node/commit/dcd3e54ae3842a87140cb135afacde89509d2636))
* Added SubmissionReport.libraryType mapping, given that the issue reported on BfArM repo that this shouldn't pertain to the clinical data report has been ignored so far ([e6d366f](https://github.com/dnpm-dip/central-data-node/commit/e6d366f6a3e9e161def8ce2ff33cdcffe7fd4fe9))
* Correction to SubmissionReport; Corrections/improvements to tests and test uploader ([01d84d5](https://github.com/dnpm-dip/central-data-node/commit/01d84d58d58dcf221e6f654b9b687b0c333075ba))
* Further work on MTB mappings ([ddb25f0](https://github.com/dnpm-dip/central-data-node/commit/ddb25f0ddb6e4d08e4ae4ee022e84f46d6730cf1))
* Improvements to mapping implementations ([8ce3eab](https://github.com/dnpm-dip/central-data-node/commit/8ce3eabd86778ad9146443a2ba38004155f06a74))
* Initial updating work of RD DTOs to latest specs; Adaptations of mappings pending! ([7ac8bcd](https://github.com/dnpm-dip/central-data-node/commit/7ac8bcdaf16f70ae5e1ad5c21bad204e52745c09))
* Made whole URL of BfArM API configurable instead of just the baseURL; Temporarily added mapping of TEST SubmissionReports ([14b5fc1](https://github.com/dnpm-dip/central-data-node/commit/14b5fc1250ae0ea31b5b058e99fb4df33947736d))
* MTBMappings provisionally completed ([f268828](https://github.com/dnpm-dip/central-data-node/commit/f2688282e98a7c26f57440e7ffe9aae414f1ed71))
* persist submission reports for quarter reports ([03293ab](https://github.com/dnpm-dip/central-data-node/commit/03293ab878c15d80084cbd3403373eb3d80132a2))
* Prelimimary complete mapping for RD clinical data; Added SubmissionReport mapping ([c1deb12](https://github.com/dnpm-dip/central-data-node/commit/c1deb12c9b9342bf14a199978dc181904acbdc7a))
* Refactored token provision in BfArM connector implementation ([e2e95f4](https://github.com/dnpm-dip/central-data-node/commit/e2e95f41d31ae2a4fcdeaedcd5ac405bf01bd38d))
* Updated bfarm DTOs and Mappings; Initial work on configuring a polling start time in addition to mere polling period ([72d3814](https://github.com/dnpm-dip/central-data-node/commit/72d3814435282d021c7a4aa4ea1e621496bfebff))
* Updated RD DTOs and mappings ([28fa4fe](https://github.com/dnpm-dip/central-data-node/commit/28fa4fed99dad52c17cc6f372dedfd4372932aeb))
* Work on model object for oncological submission ([f4ef252](https://github.com/dnpm-dip/central-data-node/commit/f4ef25242d08dc8663ec80feb096f3aaa45965bc))
* Work on MVH mappings ([7b8ad8b](https://github.com/dnpm-dip/central-data-node/commit/7b8ad8b0620f3cf6406be23f8f615f26ee26c3e6))
* Work on RD data mappings ([fe98877](https://github.com/dnpm-dip/central-data-node/commit/fe988771bdecf867764934cfca9ba637db5ce87a))


### Bug Fixes

* Adapted RDMappings to changed cardinality of RDDiagnosis.onsetDate ([99c9d22](https://github.com/dnpm-dip/central-data-node/commit/99c9d22191df134848797af3322e7d04d52d2e5f))
* Added missing resolution of systemic therapy recommendation "IZ" out of "IM"+"ZS" ([dda4c52](https://github.com/dnpm-dip/central-data-node/commit/dda4c52027b2c18fb324d83faa7a99e4e28b8602))
* Added recovery to avoid short-circuited Future.traverse; Improved logging output ([dcc579e](https://github.com/dnpm-dip/central-data-node/commit/dcc579e5a645edc5997741af27a44c2a0806f6c6))
* Confirmations to DIP nodes will now be processed in batches ([#7](https://github.com/dnpm-dip/central-data-node/issues/7)) ([297e69e](https://github.com/dnpm-dip/central-data-node/commit/297e69ea7beca96b416493de68ab103b8c9539ea))
* Corrected cardinality of Metadata.localCaseId ([62bb1de](https://github.com/dnpm-dip/central-data-node/commit/62bb1de2b06b54ea578b1ace48e8bd99a9bdb503))
* Dummy modification to re-trigger release action ([8e2e63c](https://github.com/dnpm-dip/central-data-node/commit/8e2e63c430ffd443ffc1c9ff2d2bb98f711a64d1))
* Finished configurability of polling start time ([9b14307](https://github.com/dnpm-dip/central-data-node/commit/9b14307f05814817ef235fe416a01ba1cf7e22ae))
* Fixed logical flaw in polling execution delay when startTime is defined; Improved error handling in DNPMConnectorImpl ([288d843](https://github.com/dnpm-dip/central-data-node/commit/288d84330f1dae4cbd7d164d64c7fdebc99e0278))
* Multiple simultaneous token fetches resolved (issue [#5](https://github.com/dnpm-dip/central-data-node/issues/5)) ([f47d66e](https://github.com/dnpm-dip/central-data-node/commit/f47d66eb1949ed95025462813875613a2baa2f5b))
* Multiple simultaneous token fetches resolved (issue [#5](https://github.com/dnpm-dip/central-data-node/issues/5)) ([f47d66e](https://github.com/dnpm-dip/central-data-node/commit/f47d66eb1949ed95025462813875613a2baa2f5b))
* Reworked ReportRepository interface and implementation to avoid resetting already submitted SubmissionReports to 'unsubmitted' when submission confirmation fails ([dae65c0](https://github.com/dnpm-dip/central-data-node/commit/dae65c0d858af19db4e8d42a4e2d8d7e850c6b90))
* Some code clean-up -- but in fact just an attempt at debugging release workflow by triggering a new (dummy) release ([e9c60e1](https://github.com/dnpm-dip/central-data-node/commit/e9c60e161fdbb75c56770dc6e34a8ca23770b3a5))


### Continuous Integration

* Minor cleanup, just to try triggering a release ([30b2ea5](https://github.com/dnpm-dip/central-data-node/commit/30b2ea59d6328d5c01e63e5244fa07406bd5d40f))

## 1.0.0 (2025-08-11)


### Features

* Adaptation of oncology DTOs and mappings to changed KDK schemata ([9120ef9](https://github.com/dnpm-dip/central-data-node/commit/9120ef9cec49ce248ce0dc7b5bed03d409e5fadf))
* Adaptations of MTB-/RD-mappings; Various bug fixes or improvements to MVHReportingService and DNPMConnectorImpl ([da6646f](https://github.com/dnpm-dip/central-data-node/commit/da6646f1fc53c34d53db436b2978f375783caa74))
* Added hitherto missing field Metadata.localCaseId; Adapted mappings to use new extension methods on PAtientRecord; Adapted default value for RDCase.onsetDate ([40b0187](https://github.com/dnpm-dip/central-data-node/commit/40b0187cb02c83ac5509615337b6dcc05e05269e))
* Added OncologyMolecular and other types to match oncology submission schemata ([738cc27](https://github.com/dnpm-dip/central-data-node/commit/738cc27268e889af582150ac7dc0176255561cc1))
* Added RD DTOs; Corrections/adaptations to MTB DTOs and mappings ([dcd3e54](https://github.com/dnpm-dip/central-data-node/commit/dcd3e54ae3842a87140cb135afacde89509d2636))
* Added SubmissionReport.libraryType mapping, given that the issue reported on BfArM repo that this shouldn't pertain to the clinical data report has been ignored so far ([e6d366f](https://github.com/dnpm-dip/central-data-node/commit/e6d366f6a3e9e161def8ce2ff33cdcffe7fd4fe9))
* Correction to SubmissionReport; Corrections/improvements to tests and test uploader ([01d84d5](https://github.com/dnpm-dip/central-data-node/commit/01d84d58d58dcf221e6f654b9b687b0c333075ba))
* Further work on MTB mappings ([ddb25f0](https://github.com/dnpm-dip/central-data-node/commit/ddb25f0ddb6e4d08e4ae4ee022e84f46d6730cf1))
* Improvements to mapping implementations ([8ce3eab](https://github.com/dnpm-dip/central-data-node/commit/8ce3eabd86778ad9146443a2ba38004155f06a74))
* Initial updating work of RD DTOs to latest specs; Adaptations of mappings pending! ([7ac8bcd](https://github.com/dnpm-dip/central-data-node/commit/7ac8bcdaf16f70ae5e1ad5c21bad204e52745c09))
* Made whole URL of BfArM API configurable instead of just the baseURL; Temporarily added mapping of TEST SubmissionReports ([14b5fc1](https://github.com/dnpm-dip/central-data-node/commit/14b5fc1250ae0ea31b5b058e99fb4df33947736d))
* MTBMappings provisionally completed ([f268828](https://github.com/dnpm-dip/central-data-node/commit/f2688282e98a7c26f57440e7ffe9aae414f1ed71))
* Prelimimary complete mapping for RD clinical data; Added SubmissionReport mapping ([c1deb12](https://github.com/dnpm-dip/central-data-node/commit/c1deb12c9b9342bf14a199978dc181904acbdc7a))
* Refactored token provision in BfArM connector implementation ([e2e95f4](https://github.com/dnpm-dip/central-data-node/commit/e2e95f41d31ae2a4fcdeaedcd5ac405bf01bd38d))
* Updated bfarm DTOs and Mappings; Initial work on configuring a polling start time in addition to mere polling period ([72d3814](https://github.com/dnpm-dip/central-data-node/commit/72d3814435282d021c7a4aa4ea1e621496bfebff))
* Updated RD DTOs and mappings ([28fa4fe](https://github.com/dnpm-dip/central-data-node/commit/28fa4fed99dad52c17cc6f372dedfd4372932aeb))
* Work on model object for oncological submission ([f4ef252](https://github.com/dnpm-dip/central-data-node/commit/f4ef25242d08dc8663ec80feb096f3aaa45965bc))
* Work on MVH mappings ([7b8ad8b](https://github.com/dnpm-dip/central-data-node/commit/7b8ad8b0620f3cf6406be23f8f615f26ee26c3e6))
* Work on RD data mappings ([fe98877](https://github.com/dnpm-dip/central-data-node/commit/fe988771bdecf867764934cfca9ba637db5ce87a))


### Bug Fixes

* Adapted RDMappings to changed cardinality of RDDiagnosis.onsetDate ([99c9d22](https://github.com/dnpm-dip/central-data-node/commit/99c9d22191df134848797af3322e7d04d52d2e5f))
* Added recovery to avoid short-circuited Future.traverse; Improved logging output ([dcc579e](https://github.com/dnpm-dip/central-data-node/commit/dcc579e5a645edc5997741af27a44c2a0806f6c6))
* Corrected cardinality of Metadata.localCaseId ([62bb1de](https://github.com/dnpm-dip/central-data-node/commit/62bb1de2b06b54ea578b1ace48e8bd99a9bdb503))
* Finished configurability of polling start time ([9b14307](https://github.com/dnpm-dip/central-data-node/commit/9b14307f05814817ef235fe416a01ba1cf7e22ae))
* Fixed logical flaw in polling execution delay when startTime is defined; Improved error handling in DNPMConnectorImpl ([288d843](https://github.com/dnpm-dip/central-data-node/commit/288d84330f1dae4cbd7d164d64c7fdebc99e0278))
