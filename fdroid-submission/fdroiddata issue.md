### Kitchen Archive Tool (KAT)

KAT lets you browse, search and cook from the recipes in your Nextcloud Cookbook, even when you're offline.

### Features

* Sign in through the Nextcloud app, without entering your password in KAT
* Your recipes are kept on the device and synced in the background
* Search by name, keyword, ingredient or yield, filter by category and sort the list
* Built-in cooking timer
* Edit and delete recipes, or copy them with their photo to another account
* Import a recipe from almost any recipe website by pasting its link
* Several Nextcloud accounts with quick switching
* Light and dark themes

### Requirements

* A Nextcloud server with the Cookbook app installed
* The Nextcloud Android app, signed in to that server

### Recipe import

Many recipe websites don't include data that Cookbook can read by itself. To import from them, KAT downloads the recipe page on your device and sends its web address together with the page's HTML (gzip-compressed, as the `recipe_html` form field) to a companion service at https://recipes.odiousapps.com, which extracts the recipe and returns it. The page is downloaded on the device because many recipe websites block requests from servers: earlier versions sent only the web address, but the service was often blocked from fetching the page. If the on-device download fails, only the web address is sent and the service tries to fetch the page itself. KAT then uploads the recipe to Cookbook with your own account. The service never receives your Nextcloud login or any other data, and nothing is sent unless you import a recipe.

KAT is a fork of [Nextcloud Cookbook](https://codeberg.org/MicMun/nextcloud-cookbook) by MicMun and is free software under the GNU GPL v3 or later.

## Checklist

### Policy

* [x] The app complies with the [inclusion policy](https://f-droid.org/docs/Inclusion_Policy). _Pay special attention to Quality point 6._
* [x] The original app is already in fdroid (and this fork was extended by me)
* [x] The upstream app source code repo contains the app metadata in a [Fastlane](https://gitlab.com/snippets/1895688) or [Triple-T](https://gitlab.com/snippets/1901490) folder structure. The summary and description must be included and images, icon, and changelog should also be provided for better user experience. The `en-US` locale must be included.

### Docs

* [x] Please read [the guide](https://gitlab.com/fdroid/fdroiddata/-/blob/master/CONTRIBUTING.md) first if this is your first contribution.
* [x] Please make sure your metadata follows the best practice in [our templates](https://gitlab.com/fdroid/fdroiddata/tree/master/templates).
* [x] Please read the [Build Metadata Reference](https://f-droid.org/docs/Build_Metadata_Reference/) and make sure your metadata is valid.
* [x] Please read the [Quick Start Guide](https://f-droid.org/en/docs/Submitting_to_F-Droid_Quick_Start_Guide/).

### Merge Request Setup

* [x] The title of this merge request should follow "New app: app name" format.
* [x] Please make sure your fdroiddata fork is public and your branch is not protected. See https://docs.gitlab.com/user/project/repository/branches/protected/.
* [x] Please read [our Git guide](https://gitlab.com/fdroid/wiki/-/wikis/Tips-for-fdroiddata-contributors/Git-Usage) if you don't know how to rebase your branch. Don't rebase your branch if there is no conflict.
* [x] All related [fdroiddata](https://gitlab.com/fdroid/fdroiddata/issues) and [RFP issues](https://gitlab.com/fdroid/rfp/issues) have been referenced in this merge request
* [x] Please only submit one app in one MR.

### Metadata

* [x] Metadata must be put in `metadata/<applicationId>.yml`.
* [x] Metadata must be a valid YAML file.
* [x] Metadata must use LF as line ending.
* [x] Don't add summary/description/changelog/images or anything that should be provided in upstream repo. Please check the Changes tab to make sure there is no other unrelated files added in the MR.
* [x] Releases are tagged and auto update is enabled unless there is a special reason.
* [x] There is an issue tracker and contact info of the author so that we can report bugs and contact the author.
* [x] An AuthorName must be added. It doesn't need to be the real name.
* [x] External repos are added as git submodules instead of srclibs. You can update git submodules without opening an MR in this repo and the submodule is covered by our scanner.
* [x] Enable [Reproducible Builds](https://f-droid.org/docs/Reproducible_Builds). We'll use your signature for improved security/reliability, also allowing users to switch between different channels. Do note that if you don't enable reproducible build then the apk will be signed with our key so you can't enable it later. If you can't enable this, please add the reasons here.
* [x] Setup abi split if the APK is large and the splitted ones can be much smaller.
* [x] Only the latest versions should be kept in the metadata before it's merged. If you update the metadata, please replace the old versions with the new ones.
* [x] Don't add any disabled versions in the metadata.
* [x] The `commit` field should be the full hash. Please don't use tag or branch in commit.

### Pipeline

* [x] All pipelines should pass.
* [x] All warnings and errors in the Reports tab should be fixed or explained.
* [x] F-Droid CI runners are under GitLab's FOSS program, so there's no need for you to pay for any CI time. If Gitlab starts asking for phone numbers or credit cards don't submit anything, just leave a note in the MR so we know we need to trigger the CI.

---