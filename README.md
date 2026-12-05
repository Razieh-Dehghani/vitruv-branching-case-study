# Replication Package: Branching and Merging in a Consistency-Preserving Multi-View Modelling Environment

This repository is the replication package for the paper

> *Authors: Razieh Dehghani, Fabian Eger, Jan Leber. * **Merging Models that Keep Each Other Consistent: A Conflict Classification and a Scenario-Based Evaluation on SysML and CAD Models.** Submitted to ECMFA 2027 (Journal of Object Technology).

It contains a benchmark of 14 executable merge scenarios on a SysML/CAD virtual single underlying model (V-SUM) of the
[Vitruvius](https://vitruv.tools) framework, derived from a real-world vehicle development project. The scenarios,
their conflict classification and their expected results are described in [`documents/cases.md`](documents/cases.md).
The repository also contains the study on post-merge checks with language models (`llm-study/`).

The scenarios are executed against an implementation of the replay-based merge described in

> R. Dehghani, A. Lange, M. Armbruster, L. Nguyen Phuong, T. A. Voelk, B. Jutz, M. Boss, A. Albers, T. Düser, R. Reussner, A. Koziolek.
> **Replay-Based Merge for Delta-Based Consistency Management in Multi-Model Development.** arXiv:2611.37238, 2026.
> <https://arxiv.org/abs/2611.37238>

The implementation in `Vitruv-Branching-Tool/` extends the implementation published with that work
(<https://anonymous.4open.science/r/replay-merge-multi-model-AA88/>). This case study does not propose a merge approach
of its own; it provides scenarios with expected results against which merge support for consistency-preserving
environments can be evaluated.

## Contents

| Path | Content |
|------|---------|
| `case-study/` | Metamodels, consistency preservation rules (Reactions), V-SUM setup and the scenario tests |
| `Vitruv-Branching-Tool/` | Vitruv 3.2.4-SNAPSHOT with the replay-based merge used in the study (`Vitruv`, `Vitruv-Change`) |
| `documents/cases.md` | Description and classification of all scenarios |
| `llm-study/` | Post-merge checks with language models: prompts, scripts, anonymised answers and scores (see its README) |

## Anonymisation

The models were derived from a real-world vehicle development project. The project partner's data must not be published,
so the following was masked before release; the scenario logic is unchanged:

- vehicle generations are called *V1* and *V2*;
- all CAD part identifiers are replaced by pseudonyms (`P0001`, `P0001_MIR_ASM`, ...), consistently across both CAD models, correspondence sets and tests;
- all CAD geometry (volume, surface area, bounding box) is synthetic;
- all parameter values in the SysML model and in the scenarios are fictitious;
- domain-specific component names (e.g. of safety switches and sensors) are replaced by generic names.

The original STEP files are not included; `step_parser.py` is provided to show how the JSON files were produced.

## Expected Results

Running `./mvnw clean verify -U` in `case-study/` (JDK 17) executes 16 tests of the consistency preservation rules and
the 14 scenario tests. Scenario IDs: A*n* = `CaseActivityDiagramTest.scenario`*n* (Case 1 in `documents/cases.md`),
B*n* = `CaseGenerationChangesTest.scenario`*n* (Case 2).

12 of the 14 scenarios are handled as expected. Two scenarios are merged with `SUCCESS` although the oracle expects
the merge to report a conflict:

| Scenario | Conflict | Observed |
|---|---|---|
| A6 (`CaseActivityDiagramTest.scenario6`) | Original–consequential conflict: a block deleted by a CPR is still referenced by a changed action | merged with `SUCCESS` |
| B7 (`CaseGenerationChangesTest.scenario7`) | Consequential–consequential conflict located in the correspondence model | merged with `SUCCESS` |

Maven therefore reports two test failures; this is the expected outcome. The semantic scenarios A4, B3 and B6 pass,
because their expected merge result is conflict-free; the duplicates they create are not detected by a structural
merge (see `llm-study/` for post-merge checks).

## How to Build and Run

### Prerequisites

- JDK 17 (newer JDKs may fail with `release version 17 not supported`)
- Maven 3.9 or later
- Git

### Install the Merge Implementation

```sh
cd Vitruv-Branching-Tool/Vitruv-Change/ && ./mvnw clean install -DskipTests
cd ../Vitruv/                            && ./mvnw clean install -DskipTests
```

### Run the Case Study

```sh
cd case-study/
./mvnw clean verify -U
```

### Build Troubleshooting

If the build reports unresolved generated classes, for example

```java
[ERROR] ClassName.method:XY » Unresolved compilation problems:
        cad cannot be resolved to a variable
        sysml cannot be resolved to a variable
```

rebuild with `-U` as above, which forces Maven to update its dependencies. If the problem persists, remove the
`tools/vitruv` artifacts from your local Maven repository (`~/.m2/repository/tools/vitruv`) and install the merge
implementation again.

## Project Structure

The repository consists of the case study (`case-study/`), the merge implementation it is executed against
(`Vitruv-Branching-Tool/`), the scenario descriptions (`documents/`) and the language-model study (`llm-study/`).

### Case Study

The `case-study` project is based on the [Methodologist Template](https://github.com/vitruv-tools/Methodologist-Template).
The used SysML and CAD Ecore models are located in the `model/` directory, the reactions between them in `consistency/`.

The cases and scenarios of this case study are implemented via JUnit unit tests in `vsum/src/test/`.
In the `resources/` directory, the SysML and CAD documents used for creating the models as well as the "*correspondence sets*" (CSV files that contain corresponding elements for certain models) between them are located.
The `java/tools/vitruv/branchingcasestudy/vsum/` directory contains the actual source code used to implement the case study.
In this directory:

- `cases/` contains the scenario unit tests for each case,
- `reactions/` contains a test file for the defined reactions between the two models,
- `util/base/` contains a base class and user interactor for the unit tests, and
- `util/parser/` contains parsers for both types of model documents.

### Merge Implementation

`Vitruv-Branching-Tool/` contains Vitruv 3.2.4-SNAPSHOT with Git-based branching and the replay-based merge. It
extends the implementation published with the replay-based merge
(<https://anonymous.4open.science/r/replay-merge-multi-model-AA88/>). Each commit stores the models, the
correspondences, the element identifiers and a log of the original changes. A merge detects conflicts between the
original changes of both branches by element UUID and feature, including conflicts on references, and blocks the merge
until they are resolved with a resolution provider; it then replays the original changes of the source branch on the
target branch through the consistency preservation rules, so that consequential changes are regenerated. Merges with
unresolved indirect conflicts are blocked as well. Fast-forward merges also commit the V-SUM data.

## V-SUM Setup

This chapter describes the used models and CPRs of the V-SUM in this project.

### Used Models

In this case study, two different models are used: A **SysML** (Systems Markup Language) model and a **CAD** (Computer-Aided Design) model.

The SysML model aims to represent the SysML specification as completely as possible.
It keeps hold of the various SysML elements (such as blocks, associations, properties etc.) and also keeps the structure of the represented SysML model intact.

The CAD model treats each independent part as a so-called *namespace*.
Each namespace can have an arbitrary amount of parameters (numerical, textual etc.) and shapes (geometric information; not used in this project).
The CAD model is then just a collection of all namespaces with no further hierarchical or positional information.

### Consistency Preservation

Consistency between the two models in the V-SUM is mainly kept in two ways:

- One-to-many correspondence of blocks and namespaces
- Correspondence of equally named properties and parameters in corresponding blocks and namespaces

#### Blocks and Namespaces

Every SysML block must correspond to at least one, but possibly more, CAD namespaces.
When a new block is created, a corresponding namespace will automatically be created for it.

A CAD Namespace may, but is not required to, correspond to some SysML blocks.
This is because there may be parts in the CAD model which are simply not represented in the SysML model (e.g. individual screws).

#### Properties and Parameters

In SysML, parameters are represented as *ValueProperties*, which contain an *EString* as their value.
For CAD namespaces, there are three different types of parameters that differentiate between the contained data type:

- *NumericParameter* (contains an *EFloat*)
- *StringParameter* (contains an *EString*)
- *BooleanParameter* (contains an *EBoolean*)

There is also a *Coordinate* parameter available in the CAD model, but this one is ignored here since it doesn’t have a fitting SysML counterpart.

Parameters of corresponding blocks and namespaces are also made corresponding if they have an equal *name* attribute.
A name change (renaming) is then also propagated to the other model, as well as changes to the value of the property or parameter.

When creating a property or parameter in any of the two models and there is a property or parameter with the same name present in the other model, the two elements are automatically made corresponding.
Else, the user gets the option to create a corresponding property or parameter holding the same value in the other model.
If the user created a SysML *ValueProperty*, they also get to choose which type of parameter (Numeric / String / Boolean) to create in the CAD model; the CAD parameters always create a *ValueProperty*.


## Implementation

This chapter describes the implementation of the various components in this project, beginning with the source document reading and ending with the final scenario implementation.

### Source Documents

A case study evaluates within a real-world context.
To ensure this in the case study, real documents are used to instantiate the V-SUM.

#### SysML Model

The SysML model for this case study was not contained in the real dataset, but rather carefully created based on the development documents and the CAD model.
The model consists of two packages:

- The *structure* package, which contains a Block Definition Diagram (BDD) for the brake system.
This diagram is primarily based on the hierarchy of objects in the CAD files.
- The *activities* package, which contains the "*ApplyBrake*" activity.

#### CAD Files

In the original study, the CAD files came directly from the partner's dataset. **They are not part of this artifact.** Instead, `vsum/src/test/resources/cad/json/` contains anonymised JSON files with the same assembly structure, pseudonymised part identifiers and synthetic geometry.


### Model Parsing

In order to import the models from the source documents into the V-SUM, the existing documents need to be parsed into their respective Ecore model format.
For this purpose, there are two parsers for each model type.

The created parsers are not general-purpose parsers into the Ecore model format.
They are specifically tailored to the needs of this case study and therefore can only parse specific model elements in certain ways.

#### SysML

The SysML 1.6 standard is based on the UML standard.
Therefore, the SysML model file, which is just a `.uml` file, can be parsed using an existing UML parser.
Due to the used elements in this project, no further parsing logic (e.g. stereotype handling) needs to be implemented for the UML parsing.
The only place where a SysML element must be recognized is when parsing a UML class into a SysML block; however, the SysML block is the only element which uses the UML class as its representation in the UML model and can therefore be directly parsed.

The `SysMLParser` uses the `UMLSwitch` from the `uml2` package to parse the UML elements.
This allows a dedicated parsing logic to be written for each element.
The `UMLSwitch` then calls the most specific parsing method for each element.
To avoid parsing elements multiple times or being stuck in an infinite parsing loop, the parser remembers which SysML element was parsed for which UML element.

To make the parsing logic reusable, each element type from the SysML Ecore model gets one or two dedicated parsing methods, depending on whether or not is it instantiable (e.g. not abstract).

Every element type gets an `initX()` method.
This method type fills an already created element with data.
If the element type inherits attributes from another element type (e.g. a *Model* inherits the attributes of a *Package*), then the initialization method of the super type is also called, leading to recursively filling the element with data until a *root type* without a super type is initialized.

To actually create the elements, each instantiable element type also gets a `caseX()` method.
These methods are called by the `UMLSwitch` and create the desired element by instantiating it and calling the respective initialization method to fill the object with data.
The created element is then cached and returned.

#### CAD

The CAD files that were used for this project are in the *STEP* format.
This format does not directly contain geometrical information, but rather a set of instructions on how to create the model inside of a CAD modelling program.
Therefore, parsing the model directly from these files is not really practicable since all model building logic would need to be implemented.
Also, there are no good ways to programmatically work on a STEP-encoded CAD model inside of Java.

For this reason, the CAD parsing process has been split into two steps.
The first step consists of extracting the desired information from the STEP file and putting it into a generic interchange format.
In the second step, the extracted data can then be directly used to create the CAD Ecore model.

Nevertheless, for the first step there needs to be some sort of tooling to retrieve information from the STEP file.
For this, the open-source CAD modelling program [FreeCAD](https://www.freecad.org/index.php) was used.
This program exposes Python libraries that can be imported into a script and be used to perform actions on a loaded CAD model.

To extract the data from the STEP file, the `step_parser.py` Python script was made.
It programmatically opens the STEP file and extracts generic information, e.g. volume or surface area, from all found geometric objects inside of the model.
Each of those objects is then stored in a dictionary, together with an identifier, other metadata and the extracted geometric information.

The created dictionary can then be saved into a `.json` file.
This file in turn can be opened by the Java `CADParser`.
Using the [Jackson](https://github.com/fasterxml/jackson) library, the JSON file can be parsed into a set of *Record* objects.
Those objects can then be used to create the Ecore model.

### Test Base Class

To be able to work with the branch-aware V-SUM, a lot of helper methods need to be defined to allow a higher-level interaction with the tool without needing to reimplement the same logic in all test methods.
For this reason, the `BranchAwareVSUMTestBase` serves as the abstract base class for all case implementation classes.
All case-independent, reusable logic is offloaded into this class.

#### Base Class Features

The base class is intended to be extended by the case implementation classes.
This way, it can also define own JUnit tests that are then executed by the extending classes.
The `setup()` method makes use of this and registers the correct resource factory for XMI documents as well as triggering the generation of the aforementioned JSON files for CAD models, should they not yet be present.

`setupBranching()` and `tearDown()` can be used to create and delete the V-SUM.
Since the activity diagram case with connected scenarios and the V2 changes case with independent scenarios need to call these methods at different times (to keep or delete the V-SUM state after scenarios), these methods are not implemented as JUnit tests and need to be explicitly called by the extending classes.

`loadAndConsistModels()` can be used to load existing models using the parsers and inserting them into the V-SUM in a way that certain elements are made corresponding by the reactions.
In which way the elements are consisted is defined by the respective correspondence set, which is a CSV file containing the identifiers of model elements that are to be consisted.
The correct correspondence set is identified by the file names of the given models.
Currently, the CSV file contains a SysML element identifier followed by a CAD element identifier in each row.
For simplicity, no input validation is done here.
Due to previous attempts at importing models with certain correspondences failing, the actual model insertion is done in a hardcoded way for one SysML and one CAD model.

The `modifyView()` method, which allows writing modification methods on views of the V-SUM, was copied from the Methodologist Template.
To conveniently get such a view, the `getView()` method is used with a fitting element selection condition.
For better readability, this method is only able to be accessed by methods that return a certain view on the V-SUM.
Those methods are:

- `getSysMLView()`, which returns a view on the SysML model
- `getCADView()`, which returns a view on the CAD model
- `getGlobalView()`, which returns a view on the entire V-SUM

To conveniently access specific elements in the V-SUM without needing to manually traverse the contained models, the `findElement()` method allows directly accessing elements from a view by their identifier.

Performing a commit on the current model status can be done with the `commitAndWaitForChangelog()` method, which was copied from the *Vitruvius-Branching-Test* sub-project from the branching tool repository.

#### User Interactor

Since some reactions make use of responses given by the user of Vitruvius, these results must be given in some way.
This is done with the `UserInteractor`, which is an `InteractionResultProvider` that allows directly setting the answers of certain user interactions.
The interaction results are only reset to their default values when rebuilding the V-SUM, so user interactions should be explicitly set before performing actions that may trigger user interacting reactions.

### Reactions Tests

To test the reactions made in this case study and verify their actions on the models, a dedicated `ReactionsTest` class has been written.
This class also extends the test base class, but does not make use of loading existing models.
Rather, custom models are build in-memory to test the effects of specific reactions on the V-SUM.

### Case Implementation

The actual implementation of the two cases happens in the classes `CaseActivityDiagramTest` and `CaseGenerationChangesTest`.
The "*Test*" suffix allows both classes to be run by the Surefire test plugin without needing to explicitly register them as test classes.

Each scenario is implemented as a separate test method.
In those methods, first the two branches for the stakeholders are created.
Then, each branch applies the changes of its respective stakeholder to the V-SUM.
Finally, the two branches are merged together (the first one into the second one).
Should conflicts occur, the resolution is also applied in the second branch.
In the activity diagram case, the result of the second branch is also merged onto the "main" branch with a fast-forward merge.
