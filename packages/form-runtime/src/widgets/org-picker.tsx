/**
 * 组织选择（org/org_multi 默认组件；选班组 = org + 范围限定）：pickerOptions.org
 * 供给 TreePanel；端口未注入时按不透明业务键直填降级（D13 单门）。
 */

import { personPickerOf } from "./person-picker";

export const OrgPickerWidget = personPickerOf("org");
