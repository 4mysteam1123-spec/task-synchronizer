# Атрибуты «Сферы.Задач», которых нет: что предстоит завести

Поток `sfera-tfs-products` объявляет **все** поля семи типов проекта `Products`,
включая те, чьего атрибута в «Сфере.Задачах» не существует вовсе (TSP-20, D-P10). Их код
[реестр полей](../../../docs/tfs-workitem-field-registry.md) **сформировал** из ссылочного
имени TFS механическим правилом, а не взял из
[сводной таблицы](../../../docs/tfs-sfera-field-mapping.md), — и это ровно тот признак,
по которому строка попала в перечень ниже.

**Зачем перечень.** «Сфера» отвечает `400` на атрибут, которого не знает; отказ не транзиентен
и роняет **создание записи целиком**, а не одно поле, и повторяется на каждом такте. Проверить
состав атрибутов заранее платформа не может — схем внешних систем она не читает (D9 и D10
сняты). Поэтому первый прогон против настоящей «Сферы» — **проход обнаружения**, а не включение
потока: его исход — этот перечень, сокращённый до пустого.

**Как перечень получен, чтобы его можно было пересобрать.** Взяты строки реестра, применимые
к семи карточкам `Products`; из них оставлены те, чьего кода нет в колонке
«Код атрибута «Сферы.Задач»» сводной таблицы. Сводная таблица источником **состава** не
является (TSP-2) и здесь им не служит: она отвечает на другой вопрос — какие атрибуты
«Сферы» существуют, — и это её собственный предмет.

**Строк — 157.** Изменение `tfs-sfera-products-flow` оценивало их в 160 по прикидке;
измерение даёт 157, и расхождение названо здесь, а не сглажено: правило выше
воспроизводимо, а прикидка — нет.

**«Тип поля в Sfera»** — тип, которым атрибут предстоит завести; `—` означает, что реестр
относит код к системным атрибутам «Сферы», то есть заводить его не нужно.

| Код атрибута | Поле TFS (`refname`) | Название | `kind` | Тип поля в Sfera | Карточки `Products` |
| --- | --- | --- | --- | :---: | --- |
| `3rdCountryAccess` | `KL.3RdCountryAccess` | 3RdCountryAccess | `enum` | `dictionary` | `SRV` |
| `alibabaReqsExpectedDate` | `KL.Alibaba_Reqs_Expected_Date` | Alibaba Reqs Expected Date | `scalar` | `dateTime` | `SRV` |
| `app` | `KL.App` | App | `scalar` | `string` | `MST` |
| `areaPathForISYRisks` | `KL.AreaPathForISYRisks` | Area Path for ISY Risks | `scalar` | `string` | `SRV` |
| `assignedToForISYRisks` | `KL.AssignedToForISYRisks` | Assigned To for ISY Risks | `user` | `user` | `SRV` |
| `basicPlannedDate` | `KL.BasicPlannedDate` | Basic Planned Date | `scalar` | `dateTime` | `SRV` |
| `basicReadyDate` | `KL.BasicReadyDate` | Basic Ready Date | `scalar` | `dateTime` | `SRV` |
| `basicReqsExpectedDate` | `KL.Basic_Reqs_Expected_Date` | Basic Reqs Expected Date | `scalar` | `dateTime` | `SRV` |
| `basicSecurityComplianceStatus` | `KL.BasicSecurityComplianceStatus` | Basic Security Compliance Status | `enum` | `dictionary` | `SRV` |
| `basicSecurityComplianceStatusDate` | `KL.BasicSecurityComplianceStatusDate` | Basic Security Compliance Status Date | `scalar` | `dateTime` | `SRV` |
| `brqAssingedTo` | `KL.BRQ_AssingedTo` | BRQ Assinged To | `user` | `user` | `SRV` |
| `buildsNumber` | `KL.BuildsNumber` | Builds Number | `scalar` | `string` | `MST` |
| `certificateStartDate` | `KL.CertificateStartDate` | Certificate Start Date | `scalar` | `dateTime` | `CRT` |
| `cloud` | `KL.Cloud` | Cloud | `enum` | `dictionary` | `PRD`, `SRV` |
| `cloudDeploy` | `KL.CloudDeploy` | CloudDeploy | `enum` | `dictionary` | `SRV` |
| `cloudReqsExpectedDate` | `KL.Cloud_Reqs_Expected_Date` | Cloud Reqs Expected Date | `scalar` | `dateTime` | `SRV` |
| `codeSignRegsExpectedDate` | `KL.CodeSign_Regs_Expected_Date` | CodeSign Regs Expected Date | `scalar` | `dateTime` | `SRV` |
| `comment` | `KL.Comment` | Comment | `scalar` | `text` | `SRV` |
| `compliance` | `KL.IS.Compliance` | Compliance | `scalar` | `string` | `SRV` |
| `complianceDate` | `KL.IS.Compliance_Date` | Compliance Date | `scalar` | `dateTime` | `SRV` |
| `containerDeploy` | `KL.ContainerDeploy` | ContainerDeploy | `enum` | `dictionary` | `SRV` |
| `containerOrchestration` | `KL.ContainerOrchestration` | Container Orchestration | `enum` | `dictionary` | `SRV` |
| `containerReqsExpectedDate` | `KL.Container_Reqs_Expected_Date` | Container Reqs Expected Date | `scalar` | `dateTime` | `SRV` |
| `containers` | `KL.Containers` | Containers | `enum` | `dictionary` | `SRV` |
| `copyDatesToBRQitems` | `KL.Copy_DatesToBRQitems` | Copy Dates to BRQ items | `enum` | `dictionary` | `SRV` |
| `createISYRisksInTFS` | `KL.CreateISYRisksInTFS` | Create ISY Risks in TFS | `enum` | `dictionary` | `SRV` |
| `createItemsForUpdates` | `KL.CreateItemsForUpdates` | Create items for updates | `enum` | `dictionary` | `SRV` |
| `createWIIfUseAPI` | `KL.Create_WI_if_use_API` | Create WI if use API | `enum` | `dictionary` | `SRV` |
| `criticalForBusinessInIntellectualProperty` | `KL.CriticalForBusinessInIntellectualProperty` | Critical for business in intellectual property | `enum` | `dictionary` | `SRV` |
| `criticalForConsumerBusiness` | `KL.CriticalForConsumerBusiness` | Critical for Consumer business | `enum` | `dictionary` | `SRV` |
| `criticalForCorporateBusiness` | `KL.CriticalForCorporateBusiness` | Critical for Corporate business | `enum` | `dictionary` | `SRV` |
| `criticalFunctionalAreasOfBusiness` | `KL.CriticalFunctionalAreasOfBusiness` | Critical Functional Areas of Business | `scalar` | `string` | `SRV` |
| `criticalityRating` | `KL.Criticality_rating` | Criticality rating | `scalar` | `number` | `SRV` |
| `currentCompliance` | `KL.IS.Current_Compliance` | Current Compliance | `scalar` | `string` | `SRV` |
| `dateDeviation` | `KL.DateDeviation` | Date Deviation | `scalar` | `number` | `MST` |
| `dateState` | `KL.DateState` | Date State | `enum` | `dictionary` | `MST` |
| `department` | `KL.Department` | Department | `enum` | `string` | `SRV` |
| `deploySharedResources` | `KL.DeploySharedResources` | DeploySharedResources | `scalar` | `string` | `SRV` |
| `directCommunicationClientsUsers` | `KL.DirectCommunicationClientsUsers` | Direct communication with clients and users | `enum` | `dictionary` | `SRV` |
| `excludeReason` | `KL.PSI.ExcludeReason` | Exclude from public security issue reason | `enum ⚠` | `dictionary` | `APP`, `SRV` |
| `familyName` | `KL.FamilyName` | Family Name | `scalar` | `string` | `APP` |
| `folderWithBuilds` | `KL.FolderWithBuilds` | Folder With Builds | `scalar` | `text` | `MST` |
| `fuzzingTesting` | `KL.FuzzingTesting` | Fuzzing Testing | `scalar` | `text` | `SRV` |
| `gdprReqsExpectedDate` | `KL.GDPR_Reqs_Expected_Date` | GDPR Reqs Expected Date | `scalar` | `dateTime` | `SRV` |
| `goldReqsExpectedDate` | `KL.Gold_Reqs_Expected_Date` | Gold Reqs Expected Date | `scalar` | `dateTime` | `SRV` |
| `highPAreaPath` | `KL.HighPAreaPath` | High priority Area Path | `scalar` | `string` | `SRV` |
| `highPAssingedTo` | `KL.HighP_AssingedTo` | High priority Assinged To | `user` | `user` | `SRV` |
| `highPIterationPath` | `KL.HighPIterationPath` | High priority Iteration Path | `scalar` | `string` | `SRV` |
| `highPWorkItemType` | `KL.HighP_WorkItemType` | High priority Workitem type | `enum` | `dictionary` | `SRV` |
| `hlaLink` | `KL.HLALink` | HLALink | `scalar` | `text` | `SRV` |
| `hvaNote` | `KL.HVANote` | HVA Note | `scalar` | `text` | `SRV` |
| `ignoreExpDateConfig` | `KL.Ignore_Exp_Date_Config` | Ignore configuration rules for Expected Date | `enum` | `dictionary` | `SRV` |
| `inReview` | `KL.IS.InReview` | In Review | `scalar` | `boolean` | `SRV` |
| `inReviewDate` | `KL.IS.In_Review_Date` | In Review Date | `scalar` | `dateTime` | `SRV` |
| `informationOnProgress` | `KL.InformationOnProgress` | Information On Progress | `scalar` | `text` | `MST` |
| `internetAccess` | `KL.InternetAccess` | InternetAccess | `enum` | `dictionary` | `SRV` |
| `internetAdminAccess` | `KL.InternetAdminAccess` | InternetAdminAccess | `enum` | `dictionary` | `SRV` |
| `isHVA` | `KL.IsHVA` | Is HVA | `enum` | `dictionary` | `SRV` |
| `isHvaFilled` | `KL.IsHvaFilled` | Is Hva Filled | `scalar` | `boolean` | `SRV` |
| `isIT` | `KL.IsIT` | Is IT | `enum` | `dictionary` | `SRV` |
| `isReqsLink` | `KL.ISReqsLink` | ISReqsLink | `scalar` | `text` | `SRV` |
| `isSensitiveCriticalPII` | `KL.IsSensitiveCriticalPII` | Is sensitive critical PII | `enum` | `dictionary` | `SRV` |
| `isTransport` | `KL.IsTransport` | Is transport | `enum` | `dictionary` | `SRV` |
| `iterationPathForISYRisks` | `KL.IterationPathForISYRisks` | Iteration Path for ISY Risks | `scalar` | `string` | `SRV` |
| `k8sReqsExpectedDate` | `KL.K8s_Reqs_Expected_Date` | K8s Reqs Expected Date | `scalar` | `dateTime` | `SRV` |
| `kgzDate` | `KL.KgzDate` | Kyrgyzstan Date | `scalar` | `dateTime` | `APP`, `PRL` |
| `klProductManager` | `KL.ProductManager` | Product Manager (PM) | `user` | `user` | `PRD` |
| `klsAccess` | `KL.KLSAccess` | KLSAccess | `enum` | `dictionary` | `SRV` |
| `linkToTheForum` | `KL.LinkToTheForum` | Link To The Forum | `scalar` | `text` | `MST` |
| `lowPAreaPath` | `KL.LowPAreaPath` | Low priority Area Path | `scalar` | `string` | `SRV` |
| `lowPAssingedTo` | `KL.LowP_AssingedTo` | Low priority Assinged To | `user` | `user` | `SRV` |
| `lowPIterationPath` | `KL.LowPIterationPath` | Low priority Iteration Path | `scalar` | `string` | `SRV` |
| `lowPWorkItemType` | `KL.LowP_WorkItemType` | Low priority Workitem type | `enum` | `dictionary` | `SRV` |
| `netDataBase` | `KL.NetDataBase` | NetDataBase | `enum` | `dictionary` | `SRV` |
| `networkInterConnection` | `KL.NetworkInterConnection` | NetworkInterConnection | `enum` | `dictionary` | `SRV` |
| `networkIsolated` | `KL.NetworkIsolated` | NetworkIsolated | `enum` | `dictionary` | `SRV` |
| `networkTest` | `KL.NetworkTest` | NetworkTest | `enum` | `dictionary` | `SRV` |
| `noDDOSReqsExpectedDate` | `KL.NoDDOS_Reqs_Expected_Date` | No_DDoS Reqs Expected Date | `scalar` | `dateTime` | `SRV` |
| `orchestrationReqsExpectedDate` | `KL.Orchestration_Reqs_Expected_Date` | Orchestration Reqs Expected Date | `scalar` | `dateTime` | `SRV` |
| `pdAreaPath` | `KL.PD_AreaPath` | PD Service Area Path | `scalar` | `string` | `SRV` |
| `pdAssingedTo` | `KL.PD_AssingedTo` | PD Assinged To | `user` | `user` | `SRV` |
| `pdInstanceId` | `KL.PD_InstanceId` | PD Instance id | `scalar` | `string` | `SRV` |
| `pdIterationPath` | `KL.PD_IterationPath` | PD Service Iteration Path | `scalar` | `string` | `SRV` |
| `pdName` | `KL.PD_Name` | PD Name | `scalar` | `string` | `SRV` |
| `pdRequestsAccount` | `KL.PdRequestsAccount` | Pd Request Account | `scalar` | `string` | `SRV` |
| `pdWorkItemType` | `KL.PD_WorkItemType` | PD Work Item Type | `enum` | `dictionary` | `SRV` |
| `pii` | `KL.PII` | PII | `enum` | `dictionary` | `SRV` |
| `piiCategories` | `KL.PIICategories` | PIICategories | `scalar` | `string` | `SRV` |
| `piiDataExport` | `KL.PIIDataExport` | PIIDataExport | `enum` | `dictionary` | `SRV` |
| `piiDataRemoval` | `KL.PIIDataRemoval` | PIIDataRemoval | `enum` | `dictionary` | `SRV` |
| `piiDataUSers` | `KL.PIIDataUSers` | PIIDataUSers | `scalar` | `string` | `SRV` |
| `piiDataUsersNumber` | `KL.PIIDataUsersNumber` | PIIDataUsersNumber | `enum` | `dictionary` | `SRV` |
| `piiExtCompanies` | `KL.PIIExtCompanies` | PIIExtCompanies | `scalar` | `text` | `SRV` |
| `piiNumber` | `KL.PIINumber` | PIINumber | `enum` | `dictionary` | `SRV` |
| `piiProcGoals` | `KL.PIIProcGoals` | PIIProcGoals | `scalar` | `text` | `SRV` |
| `piiRetentionPeriod` | `KL.PIIRetentionPeriod` | PIIRetentionPeriod | `enum` | `dictionary` | `SRV` |
| `piiSendingCountries` | `KL.PIISendingCountries` | PIISendingCountries | `scalar` | `string` | `SRV` |
| `piiSources` | `KL.PIISources` | PIISources | `scalar` | `string` | `SRV` |
| `piiStorageCountries` | `KL.PIIStorageCountries` | PIIStorageCountries | `scalar` | `string` | `SRV` |
| `piiSubjects` | `KL.PIISubjects` | PIISubjects | `scalar` | `string` | `SRV` |
| `platinumReqsExpectedDate` | `KL.Platinum_Reqs_Expected_Date` | Platinum Reqs Expected Date | `scalar` | `dateTime` | `SRV` |
| `prefixForISYRisks` | `KL.PrefixForISYRisks` | Prefix for ISY Risks | `scalar` | `string` | `SRV` |
| `prewarningtime` | `KL.prewarningtime` | Pre-warning time | `scalar` | `number` | `SRV` |
| `privacyReqsExpectedDate` | `KL.Privacy_Reqs_Expected_Date` | Privacy Reqs Expected Date | `scalar` | `dateTime` | `SRV` |
| `processingOfficer` | `KL.ProcessingOfficer` | ProcessingOfficer | `user` | `user` | `SRV` |
| `productLines` | `KL.ProductLines` | Product Lines | `enum` | `dictionary` | `MST` |
| `productRelated` | `KL.ProductRelated` | Product Related | `enum` | `dictionary` | `SRV` |
| `reBasicPlannedDate` | `KL.Re_BasicPlannedDate` | Re_Basic Planned Date | `scalar` | `dateTime` | `SRV` |
| `reBasicReadyDate` | `KL.Re_BasicReadyDate` | Re_Basic Ready Date | `scalar` | `dateTime` | `SRV` |
| `reBasicSecurityComplianceStatus` | `KL.Re_BasicSecurityComplianceStatus` | Re_Basic Security Compliance Status | `enum` | `dictionary` | `SRV` |
| `reBasicSecurityComplianceStatusDate` | `KL.Re_BasicSecurityComplianceStatusDate` | Re_Basic Security Compliance Status Date | `scalar` | `dateTime` | `SRV` |
| `reSilverPlannedDate` | `KL.Re_SilverPlannedDate` | Re_Silver Planned Date | `scalar` | `dateTime` | `SRV` |
| `reSilverReadyDate` | `KL.Re_SilverReadyDate` | Re_Silver Ready Date | `scalar` | `dateTime` | `SRV` |
| `reSilverSecurityComplianceStatus` | `KL.Re_SilverSecurityComplianceStatus` | Re_Silver Security Compliance Status | `enum` | `dictionary` | `SRV` |
| `reSilverSecurityComplianceStatusDate` | `KL.Re_SilverSecurityComplianceStatusDate` | Re_Silver Security Compliance Status Date | `scalar` | `dateTime` | `SRV` |
| `recoveryPointObjective` | `KL.Recovery_Point_Objective` | Recovery Point Objective | `scalar` | `number` | `SRV` |
| `recoveryTimeObjective` | `KL.Recovery_Time_Objective` | Recovery Time Objective | `scalar` | `number` | `SRV` |
| `releasesJSON` | `KL.Releases_JSON` | Releases JSON | `scalar` | `text` | `CRT` |
| `requestedProducts` | `KL.RequestedProducts` | Requested Products | `scalar` | `string` | `CRT` |
| `restInternetAccess` | `KL.RestInternetAccess` | RestInternetAccess | `enum` | `dictionary` | `SRV` |
| `roadMappptxorderENG` | `KL.RoadMappptxorderENG` | RoadMap pptx order ENG | `scalar` | `number` | `APP`, `PRD` |
| `roadMappptxorderRU` | `KL.RoadMappptxorderRU` | RoadMap pptx order RU | `scalar` | `number` | `APP`, `PRD` |
| `saasIntegration` | `KL.SaasIntegration` | SaasIntegration | `enum` | `dictionary` | `SRV` |
| `scaReqsExpectedDate` | `KL.Sca_Reqs_Expected_Date` | SCA Reqs Expected Date | `scalar` | `dateTime` | `SRV` |
| `scrilPilotReqsExpectedDate` | `KL.ScrilPilot_Reqs_Expected_Date` | ScrilPilot Reqs Expected Date | `scalar` | `dateTime` | `SRV` |
| `sdlCertificationLevel` | `KL.SDLCertificationLevel` | SDL Certification Level | `enum` | `dictionary` | `PRL` |
| `securityChampion` | `KL.SecurityChampion` | Security Champion | `user` | `user` | `APP`, `SRV` |
| `serviceAreaPath` | `KL.ServiceAreaPath` | Service Area Path | `scalar` | `string` | `SRV` |
| `serviceCategory` | `KL.Service_Category` | Service Category | `enum ⚠` | `dictionary` | `SRV` |
| `serviceSeverityLevel` | `KL.Service_severity_level` | Service severity level | `enum` | `dictionary` | `SRV` |
| `serviceTFSproject` | `KL.ServiceTFSproject` | Service TFS project | `scalar` | `string` | `SRV` |
| `serviceTechTeam` | `KL.ServiceTech_Team` | ServiceTech Team | `scalar` | `string` | `SRV` |
| `serviceTechTeam2` | `KL.ServiceTech_Team2` | ServiceTech Team2 | `scalar` | `text` | `SRV` |
| `serviceType` | `KL.ServiceType` | Service Type | `enum` | `dictionary` | `SRV` |
| `silverPlannedDate` | `KL.SilverPlannedDate` | Silver Planned Date | `scalar` | `dateTime` | `SRV` |
| `silverReadyDate` | `KL.SilverReadyDate` | Silver Ready Date | `scalar` | `dateTime` | `SRV` |
| `silverReqsExpectedDate` | `KL.Silver_Reqs_Expected_Date` | Silver Reqs Expected Date | `scalar` | `dateTime` | `SRV` |
| `silverSecurityComplianceStatus` | `KL.SilverSecurityComplianceStatus` | Silver Security Compliance Status | `enum` | `dictionary` | `SRV` |
| `silverSecurityComplianceStatusDate` | `KL.SilverSecurityComplianceStatusDate` | Silver Security Compliance Status Date | `scalar` | `dateTime` | `SRV` |
| `staticAnalysis` | `KL.StaticAnalysis` | Static Analysis | `scalar` | `text` | `SRV` |
| `supportAfter2031Allowed` | `KL.SupportAfter2031Allowed` | Support After 2031 Allowed | `scalar` | `boolean` | `APP` |
| `syncedWorkItem` | `KL.SyncedWorkItem` | Synced WorkItem | `scalar` | `number` | `MST` |
| `target` | `KL.Target` | Target | `scalar` | `text` | `MST` |
| `technicalPartners` | `KL.TechnicalPartners` | Technical Partners | `scalar` | `string` | `CRT` |
| `technologicalCriticality` | `KL.TechnologicalCriticality` | Technological criticality | `scalar` | `string` | `SRV` |
| `testCompletionDate` | `KL.TestCompletionDate` | Test completion date | `scalar` | `dateTime` | `MST` |
| `tfsProjectForISYRisks` | `KL.TFSProjectForISYRisks` | TFS Project for ISY Risks | `scalar` | `string` | `SRV` |
| `tlsLegacyReqsExpectedDate` | `KL.TLSLegacy_Reqs_Expected_Date` | TLSLegacy Reqs Expected Date | `scalar` | `dateTime` | `SRV` |
| `topDepartments` | `KL.TopDepartments` | Top Departments | `scalar` | `string` | `SRV` |
| `uniRepoPilotReqsExpectedDate` | `KL.UniRepoPilot_Reqs_Expected_Date` | UniRepoPilot Reqs Expected Date | `scalar` | `dateTime` | `SRV` |
| `useDataForTFSItemsFrom` | `KL.UseDataForTFSItemsFrom` | Use Data for TFS items from | `enum` | `dictionary` | `SRV` |
| `userSecretStorage` | `KL.UserSecretStorage` | UserSecretStorage | `scalar` | `string` | `SRV` |
| `uzDate` | `KL.UzDate` | Uzbekistan Date | `scalar` | `dateTime` | `APP`, `PRL` |
| `waitingReviewDate` | `KL.IS.Waiting_Review_Date` | Waiting Review Date | `scalar` | `dateTime` | `SRV` |
| `webInternalAccess` | `KL.WebInternalAccess` | WebInternalAccess | `enum` | `dictionary` | `SRV` |
| `webInternetAccess` | `KL.WebInternetAccess` | WebInternetAccess | `enum` | `dictionary` | `SRV` |
| `workItemTypeForISYRisks` | `KL.WorkItemTypeForISYRisks` | WorkItem type for ISY Risks | `enum` | `dictionary` | `SRV` |
