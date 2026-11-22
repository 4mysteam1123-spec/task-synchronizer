# Атрибуты «Сферы.Задач», которых нет: что предстоит завести

Поток `sfera-tfs-kavkis` объявляет **все** поля шести типов проекта `KAVKIS`,
включая те, чьего атрибута в «Сфере.Задачах» не существует вовсе (TSP-20, D-P10, наследуется
через TSK-1). Их код [реестр полей](../../../docs/tfs-workitem-field-registry.md)
**сформировал** из ссылочного имени TFS механическим правилом, а не взял из
[сводной таблицы](../../../docs/tfs-sfera-field-mapping.md), — и это ровно тот признак,
по которому строка попала в перечень ниже.

**Зачем перечень.** «Сфера» отвечает `400` на атрибут, которого не знает; отказ не транзиентен
и роняет **создание записи целиком**, а не одно поле, и повторяется на каждом такте. Проверить
состав атрибутов заранее платформа не может — схем внешних систем она не читает (D9 и D10
сняты). Поэтому первый прогон против настоящей «Сферы» — **проход обнаружения**, а не включение
потока: его исход — этот перечень, сокращённый до пустого.

**Как перечень получен, чтобы его можно было пересобрать.** Взяты строки реестра, применимые
к шести карточкам `KAVKIS`; из них оставлены те, чьего кода нет в колонке
«Код атрибута «Сферы.Задач»» сводной таблицы. Сводная таблица источником **состава** не
является (TSP-2) и здесь им не служит: она отвечает на другой вопрос — какие атрибуты
«Сферы» существуют.

**Строк — 112.**

**«Тип поля в Sfera»** — тип, которым атрибут предстоит завести; `—` означает, что реестр
относит код к системным атрибутам «Сферы», то есть заводить его не нужно.

| Код атрибута | Поле TFS (`refname`) | Название | `kind` | Тип поля в Sfera | Карточки `KAVKIS` |
| --- | --- | --- | --- | :---: | --- |
| `abNotificationsState` | `KL.ABNotificationsState` | Notifications state | `enum ⚠` | `dictionary` | `REQ` |
| `amrRobotTag` | `KL.AMRRobotTag` | AMRRobotTag | `scalar` | `string` | `CHR` |
| `analysis` | `Microsoft.VSTS.CMMI.Analysis` | Analysis | `scalar` | `text` | `KAV_ISS` |
| `analysisDone` | `KL.AnalysisDone` | Analysis Done | `enum` | `dictionary` | `KAV_BUG` |
| `analysisDoneDate` | `KL.AnalysisDoneDate` | Analysis Done Date | `scalar` | `dateTime` | `KAV_BUG` |
| `analysisFinishDate` | `KL.AnalysisFinishDate` | Analysis Finish Date | `scalar` | `dateTime` | `KAV_ISS` |
| `analysisHLE` | `KL.Analysis_HLE` | Analysis HLE | `scalar` | `number` | `REQ` |
| `analysisStartDate` | `KL.AnalysisStartDate` | Analysis Start Date | `scalar` | `dateTime` | `KAV_BUG`, `KAV_ISS` |
| `approvalInitiator` | `KL.Approval_initiator` | Approval initiator | `user` | `user` | `KAV_BUG` |
| `category` | `KL.Category` | Category | `enum ⚠` | `dictionary` | `REQ` |
| `compBugLink` | `KL.CompBugLink` | CompBugLink | `scalar` | `string` | `KAV_BUG` |
| `coordinator` | `KL.Coordinator` | Coordinator | `user` | `user` | `KAV_BUG` |
| `correctiveActionActualResolution` | `Microsoft.VSTS.CMMI.CorrectiveActionActualResolution` | Corrective Action Actual Resolution | `scalar` | `text` | `KAV_ISS` |
| `correctiveActionPlan` | `Microsoft.VSTS.CMMI.CorrectiveActionPlan` | Corrective Action Plan | `scalar` | `text` | `KAV_ISS` |
| `creationContext` | `KL.CreationContext` | Creation Context | `scalar` | `text` | `KAV_BUG` |
| `deferTo` | `KL.DeferTo` | Defer to | `enum` | `dictionary` | `KAV_BUG` |
| `deferUntilRelease` | `KL.DeferUntilRelease` | Defer until Release | `scalar` | `string` | `KAV_BUG` |
| `deferredUntilDate` | `KL.DeferredUntilDate` | Deferred until date | `scalar` | `dateTime` | `KAV_BUG` |
| `demoScript` | `KL.Demo_script` | Demo script | `scalar` | `text` | `REQ` |
| `devHLE` | `KL.Dev_HLE` | Dev HLE | `scalar` | `number` | `REQ` |
| `eaAlias` | `KL.EA_Alias` | EA_Alias | `scalar` | `string` | `REQ` |
| `eaGUID` | `KL.EA_GUID` | EA_GUID | `scalar` | `string` | `REQ` |
| `eaTaggedValues` | `KL.EA_TaggedValues` | EA_TaggedValues | `scalar` | `string` | `REQ` |
| `escalate` | `Microsoft.VSTS.CMMI.Escalate` | Escalate | `enum` | `dictionary` | `KAV_ISS` |
| `externalRequestID` | `KL.ExternalRequestID` | External Request ID | `scalar` | `string` | `KAV_ISS` |
| `externalTextId` | `KL.ExternalTextId` | ExternalTextId | `scalar` | `string` | `KAV_BUG` |
| `externalTrackerURL` | `KL.ExternalTrackerURL` | External Tracker URL | `scalar` | `string` | `KAV_BUG` |
| `failureTag` | `KL.FailureTag` | Failure Tag | `scalar` | `text` | `KAV_BUG` |
| `finallyTriaged` | `KL.FinallyTriaged` | Finally Triaged | `enum` | `dictionary` | `KAV_BUG` |
| `firstComplainTime` | `KL.ZUF.FirstComplainTime` | First Complain Time | `scalar` | `dateTime` | `KAV_ISS` |
| `fixPublished` | `KL.FixPublished` | Fix published | `enum` | `dictionary` | `KAV_BUG`, `REQ` |
| `foundInEnvironment` | `Microsoft.VSTS.CMMI.FoundInEnvironment` | Found In Environment | `scalar` | `string` | `KAV_BUG` |
| `hleExpectedDate` | `KL.HLE_Expected_Date` | HLE Expected Date | `scalar` | `dateTime` | `REQ` |
| `hleReadyDate` | `KL.HLE_Ready_Date` | HLE Ready Date | `scalar` | `dateTime` | `REQ` |
| `hleState` | `KL.HLE_State` | HLE State | `enum` | `dictionary` | `REQ` |
| `impactOnAMDR` | `KL.ImpactOnAMDR` | Impact on AntiMalware DR | `enum` | `dictionary` | `KAV_TSK` |
| `impactOnCFDR` | `KL.ImpactOnCFDR` | Impact on Content Filtering DR | `enum` | `dictionary` | `KAV_TSK` |
| `impactOnPerformance` | `KL.ImpactOnPerformance` | Impact on Performance | `enum` | `dictionary` | `KAV_TSK` |
| `inScopeOf` | `KL.InScopeOf` | In scope of | `enum` | `dictionary` | `KAV_BUG`, `REQ` |
| `incident` | `KL.Incident` | Incident | `enum` | `dictionary` | `KAV_BUG`, `KAV_ISS`, `REQ` |
| `incidentCloseTime` | `KL.ZUF.IncidentCloseTime` | Incident Close Time | `scalar` | `dateTime` | `KAV_ISS` |
| `incidentDuration` | `KL.IncidentDuration` | Incident Duration | `scalar` | `number` | `KAV_ISS` |
| `includedToPF` | `KL.IncludedToPF` | Included to private fix | `enum` | `dictionary` | `KAV_ISS` |
| `infosecurityReqs` | `KL.Infosecurity_Reqs` | Infosecurity_Reqs | `enum` | `dictionary` | `REQ` |
| `integratedInBranch` | `KL.IntegratedInBranch` | Integrated In Branch | `scalar` | `string` | `KAV_BUG` |
| `integratedInDriverRequired` | `KL.Integrated_In_Driver_Required` | Integrated In Driver Required | `enum` | `dictionary` | `KAV_BUG` |
| `integration` | `KL.Integration` | Integration | `enum` | `dictionary` | `CHR`, `KAV_BUG`, `REQ` |
| `integrationBuildPDK` | `KL.IntegrationBuildPDK` | Integration Build PDK | `scalar` | `string` | `KAV_BUG` |
| `isABTestRequired` | `KL.IsABTestRequired` | Is A/B Test Required | `enum` | `dictionary` | `REQ` |
| `isApprovalStarted` | `KL.IsApprovalStarted` | Is Approval Started | `enum` | `dictionary` | `KAV_BUG` |
| `isComponentWf` | `KL.IsComponentWf` | IsComponentWf | `enum` | `dictionary` | `KAV_BUG`, `KAV_ISS` |
| `isDeferred` | `KL.IsDeferred` | Is Deferred | `enum` | `dictionary` | `KAV_BUG` |
| `isDemoRequired` | `KL.Is_Demo_Required` | Is Demo Required | `enum` | `dictionary` | `REQ` |
| `isKesBug` | `KL.IsKesBug` | IsKesBug | `enum` | `dictionary` | `KAV_BUG` |
| `klCreatedBy` | `KL.CreatedBy` | CreatedBy | `user` | `user` | `CHR` |
| `klSRSLink` | `KL.SRS_Link` | SRSLink | `scalar` | `text` | `REQ` |
| `lastDeferDate` | `KL.LastDeferDate` | Last defer date | `scalar` | `dateTime` | `KAV_BUG` |
| `lastDeferIteration` | `KL.Last_defer_iteration` | Last defer iteration | `scalar` | `string` | `KAV_BUG` |
| `lastSupportReminder` | `KL.LastSupportReminder` | Last Support Reminder | `scalar` | `dateTime` | `KAV_ISS` |
| `localizationLanguage` | `KL.RND.LocalizationLanguage` | Localization language | `enum` | `dictionary` | `KAV_BUG` |
| `longComment` | `KL.LongComment` | Long Comment | `scalar` | `string` | `REQ` |
| `marketingRequirementPriority` | `KL.MarketingRequirementPriority` | Marketing Requirement Priority | `scalar` | `number` | `CHR`, `REQ` |
| `metaIteration` | `KL.MetaIteration` | MetaIteration | `scalar` | `string` | `KAV_ISS` |
| `mockupsHLE` | `KL.Mockups_HLE` | Mockups HLE | `scalar` | `number` | `REQ` |
| `needFixInBranch` | `KL.NeedFixInBranch` | Need Fix In Branch | `enum` | `dictionary` | `KAV_BUG` |
| `nonDocumentedFeatures` | `KL.Non_documented_features` | Non-documented features | `enum` | `dictionary` | `REQ` |
| `numberOfHostsAffected` | `KL.Number_of_Hosts_Affected` | Number of Hosts Affected | `scalar` | `number` | `KAV_ISS` |
| `olaCompliant` | `KL.OLA_Compliant` | OLA Compliant | `enum` | `dictionary` | `KAV_ISS` |
| `onSupportFrom` | `KL.OnSupportFrom` | On Support From | `scalar` | `dateTime` | `KAV_ISS` |
| `parentWorkItemId` | `KL.BC.ParentWorkItemId` | ParentWorkItemId | `scalar` | `number` | `KAV_BUG` |
| `pdk1` | `KL.PDK1` | PDK1 | `scalar` | `string` | `KAV_BUG` |
| `pdkBugState` | `KL.PDKBugState` | PDK Bug State | `enum ⚠` | `dictionary` | `KAV_BUG` |
| `perfIndex` | `KL.PerfIndex` | PerfIndex | `scalar` | `number` | `REQ` |
| `plannedIn` | `KL.PlannedIn` | Planned In | `scalar` | `string` | `KAV_ISS` |
| `postponedReason` | `KL.PostponedReason` | Postponed Reason | `enum` | `dictionary` | `KAV_BUG` |
| `productArea` | `KL.ProductArea` | Product Area | `enum` | `dictionary` | `KAV_ISS` |
| `productCheck` | `KL.ProductCheck` | Product Check | `enum` | `dictionary` | `REQ` |
| `proposedDeferDate` | `KL.Proposed_defer_date` | Proposed defer date | `scalar` | `dateTime` | `KAV_BUG` |
| `proposedDeferRelease` | `KL.Proposed_defer_release` | Proposed defer release | `scalar` | `string` | `KAV_BUG` |
| `reasonValidation` | `KL.ReasonValidation` | Reason Validation | `enum ⚠` | `dictionary` | `KAV_BUG` |
| `reasontodefer` | `KL.Reasontodefer` | Reason to defer | `scalar` | `text` | `KAV_BUG` |
| `reassignCount` | `KL.ReassignCount` | Reassign Count | `scalar` | `number` | `KAV_BUG` |
| `reportedInPreviousVersions` | `KL.ReportedInPreviousVersions` | Reported in previous versions | `enum` | `dictionary` | `KAV_ISS` |
| `requestToFixInPatch` | `KL.RequestToFixInPatch` | Request to fix in patch | `enum` | `dictionary` | `KAV_BUG`, `REQ` |
| `requiresReview` | `Microsoft.VSTS.CMMI.RequiresReview` | Requires Review | `enum` | `dictionary` | `KAV_TSK` |
| `requiresTest` | `Microsoft.VSTS.CMMI.RequiresTest` | Requires Test | `enum` | `dictionary` | `KAV_TSK` |
| `resolutionDaysRemaining` | `KL.ResolutionDaysRemaining` | Resolution Days Remaining | `scalar` | `number` | `KAV_ISS` |
| `resolutionHoursRemaining` | `KL.ResolutionHoursRemaining` | Resolution Hours Remaining | `scalar` | `number` | `KAV_ISS` |
| `resolveCount` | `KL.ResolveCount` | Resolve Count | `scalar` | `number` | `KAV_BUG` |
| `responseDaysRemaining` | `KL.ResponseDaysRemaining` | Response Days Remaining | `scalar` | `number` | `KAV_ISS` |
| `responseHoursRemaining` | `KL.ResponseHoursRemaining` | Response Hours Remaining | `scalar` | `number` | `KAV_ISS` |
| `responseOLACompliant` | `KL.ResponseOLACompliant` | Response OLA Compliant | `enum` | `dictionary` | `KAV_ISS` |
| `returntoproduct` | `KL.Returntoproduct` | Return to product | `enum` | `dictionary` | `KAV_BUG` |
| `riskComments` | `KL.RiskComments` | RiskComments | `scalar` | `text` | `REQ` |
| `rootCause` | `Microsoft.VSTS.CMMI.RootCause` | Root Cause | `enum` | `dictionary` | `KAV_BUG` |
| `securityAnalysisStatus` | `KL.Security_Analysis_Status` | Security analysis status | `enum` | `dictionary` | `REQ` |
| `shortComment` | `KL.ShortComment` | Short Comment | `scalar` | `string` | `REQ` |
| `srfIDFilledDate` | `KL.SRF_IDFilledDate` | SRF_ID Filled Date | `scalar` | `dateTime` | `KAV_BUG` |
| `srfidEmpty` | `KL.SRFIDEmpty` | SRF ID Emtpy | `enum` | `dictionary` | `KAV_BUG`, `KAV_ISS` |
| `symptom` | `Microsoft.VSTS.CMMI.Symptom` | Symptom | `scalar` | `text` | `KAV_BUG` |
| `targetResolveDate` | `Microsoft.VSTS.CMMI.TargetResolveDate` | Target Resolve Date | `scalar` | `dateTime` | `KAV_ISS` |
| `taskType` | `Microsoft.VSTS.CMMI.TaskType` | Task Type | `enum` | `dictionary` | `KAV_TSK` |
| `tempChangedBy` | `KL.TempChangedBy` | Temp changed by | `user` | `user` | `KAV_BUG`, `KAV_ISS` |
| `testHLE` | `KL.Test_HLE` | Test HLE | `scalar` | `number` | `REQ` |
| `totalHLE` | `KL.Total_HLE` | Total HLE | `scalar` | `number` | `REQ` |
| `userVoiceFeatureDescription` | `KL.UserVoiceFeatureDescription` | UserVoice Description | `scalar` | `text` | `REQ` |
| `userVoiceFeatureId` | `KL.UserVoiceFeatureId` | User Voice Id | `scalar` | `number` | `REQ` |
| `userVoiceFeatureTitle` | `KL.UserVoiceFeatureTitle` | UserVoice Title | `scalar` | `string` | `REQ` |
| `usersCount` | `KL.UsersCount` | Users count | `scalar` | `number` | `KAV_BUG`, `REQ` |
| `verifiedIn` | `KL.RND.VerifiedIn` | Verified In | `scalar` | `string` | `KAV_BUG` |
| `visibilityOnTheRoadmap` | `KL.Visibility_on_the_roadmap` | Visibility on the roadmap | `enum` | `dictionary` | `CHR`, `REQ` |
| `workaroundPresent` | `KL.WorkaroundPresent` | Workaround Present | `enum` | `dictionary` | `KAV_BUG` |
