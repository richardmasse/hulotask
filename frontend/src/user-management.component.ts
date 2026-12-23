import {TrashIcon} from './trash-icon.component';
import {PencilIcon} from './pencil-icon.component';
import {Component,EventEmitter,Input,Output,OnChanges} from '@angular/core';
import {FormsModule} from '@angular/forms';
import {TranslatePipe,tr} from './i18n';
/** From the weakest to the strongest, as on the server: each role includes those before it. */
export const ROLES=['NONE','READER','RUN','WRITER','ADMIN','SUPER_ADMIN'] as const;
export type Role=typeof ROLES[number];
export interface Grant {workflowRole:Role;executionRole:Role;}
interface Row extends Grant {id:string;}
export interface User {username:string;displayName:string;role:Role;enabled:boolean;grants:Record<string,Grant>;}
export interface UserRequest extends User {password:string;}
@Component({selector:'hulotask-users',standalone:true,imports:[PencilIcon,TrashIcon, FormsModule,TranslatePipe],template:`
<section class="panel"><div class="panel-header"><div><h2>{{'um.title'|t}}</h2><p>{{'um.subtitle'|t}}</p></div><button class="primary" (click)="create()">+ {{'um.create'|t}}</button></div><div class="table-scroll"><table class="data"><thead><tr><th>{{'um.col.user'|t}}</th><th>{{'um.col.role'|t}}</th><th>{{'um.col.status'|t}}</th><th>{{'um.col.scopes'|t}}</th><th><span class="sr-only">{{'common.actions'|t}}</span></th></tr></thead><tbody>@for(user of users;track user.username){<tr><td><strong>{{user.displayName}}</strong><small>{{user.username}}</small></td><td><span class="trigger">{{(user.role==='SUPER_ADMIN'?'um.role.SUPER_ADMIN':'um.role.USER')|t}}</span></td><td><span class="pill" [attr.data-state]="user.enabled?'ok':'never'">{{(user.enabled?'um.enabled':'um.disabled')|t}}</span></td><td class="muted">{{scopeText(user)}}</td><td class="row-actions"><button class="icon-button" (click)="edit(user)" [attr.aria-label]="'um.editPermissions'|t" [title]="'um.editPermissions'|t"><hulotask-pencil/></button></td></tr>}</tbody></table></div></section>
@if(form){<section class="panel user-form"><div class="panel-header"><h2>{{editing?('um.editTitle'|t:{name: form.username}):('um.create'|t)}}</h2><button class="ghost" (click)="close.emit();form=null">{{'common.close'|t}}</button></div><div class="form-grid"><label>{{'user.username'|t}}<input [attr.aria-label]="'user.username'|t" [(ngModel)]="form.username" [disabled]="editing"></label><label>{{'um.displayName'|t}}<input [attr.aria-label]="'um.displayName'|t" [(ngModel)]="form.displayName"></label><label>{{'um.col.role'|t}}<select [attr.aria-label]="'um.col.role'|t" [ngModel]="form.role==='SUPER_ADMIN'" (ngModelChange)="setSuperAdmin($event)"><option [ngValue]="false">{{'um.role.USER'|t}}</option><option [ngValue]="true">{{'um.role.SUPER_ADMIN'|t}}</option></select></label><label>{{(editing?'um.newPassword':'um.password')|t}}<input [attr.aria-label]="'user.password'|t" type="password" autocomplete="new-password" [(ngModel)]="form.password"></label><label class="check-row"><input type="checkbox" [(ngModel)]="form.enabled">{{'um.accountEnabled'|t}}</label></div>
<div class="grant-editor"><h3>{{'um.nsAccess'|t}}</h3>
@if(form.role==='SUPER_ADMIN'){<p>{{'um.adminAll'|t}}</p>}@else{
<div class="ns-access"><label class="check-row"><input type="radio" name="nsMode" [checked]="allNamespaces()" (change)="setAll(true)">{{'um.nsAll'|t}}</label>
<label class="check-row"><input type="radio" name="nsMode" [checked]="!allNamespaces()" (change)="setAll(false)">{{'um.nsSome'|t}}</label></div>
@if(!allNamespaces()){<div class="ns-choices" role="group" [attr.aria-label]="'um.nsSome'|t">@for(ns of knownNamespaces();track ns){<label class="ns-choice" [class.on]="hasNamespace(ns)"><input type="checkbox" [checked]="hasNamespace(ns)" (change)="toggleNamespace(ns,$any($event.target).checked)">{{ns}}</label>}</div>
<div class="ns-bulk"><button class="ghost small" (click)="selectAll(true)">{{'um.nsCheckAll'|t}}</button><button class="ghost small" (click)="selectAll(false)">{{'um.nsCheckNone'|t}}</button></div>}
<h3>{{'um.permissions'|t}}</h3><p>{{'um.permissionsHelp'|t}}</p>
<div class="table-scroll"><table class="data"><thead><tr><th>{{'um.col.scope'|t}}</th><th>{{'um.col.wfRole'|t}}</th><th>{{'um.col.execRole'|t}}</th><th><span class="sr-only">{{'common.actions'|t}}</span></th></tr></thead><tbody>@for(row of rows;track row){<tr><td>@if(row.id==='*'){<b>{{'um.scopeAll'|t}}</b>}@else if(row.id.endsWith('.*')){<b>{{'um.scopeNs'|t:{ns: row.id.slice(0,-2)} }}</b>}@else{<select class="scope-tree" [attr.aria-label]="'um.col.scope'|t" [(ngModel)]="row.id" (ngModelChange)="scopeChanged(row)"><option value="">{{'common.choose'|t}}</option>@for(node of scopeTree();track node.value){<option [value]="node.value" [disabled]="node.value!==row.id&&usedScope(node.value)" [class.scope-ns]="node.depth===1" [class.scope-all]="node.depth===0">{{node.label}}</option>}@if(row.id&&!workflowIds.includes(row.id)){<option [value]="row.id">{{row.id}}</option>}</select>}</td><td><select [attr.aria-label]="'um.col.wfRole'|t" [(ngModel)]="row.workflowRole" (ngModelChange)="align(row)">@for(role of workflowRoles(row);track role){<option [value]="role">{{('um.role.'+role)|t}}</option>}</select></td><td><select [attr.aria-label]="'um.col.execRole'|t" [(ngModel)]="row.executionRole" [disabled]="runs(row)" [title]="runs(row)?('um.runImplied'|t):''">@for(role of executionRoles;track role){<option [value]="role">{{('um.execRole.'+role)|t}}</option>}</select></td><td class="row-actions"><button class="icon-button trash" (click)="removeRow(row)" [attr.aria-label]="'um.removeGrant'|t" [title]="'um.removeGrant'|t"><hulotask-trash/></button></td></tr>}@empty{<tr><td colspan="4" class="empty">{{'um.noGrant'|t}}</td></tr>}</tbody></table></div><button class="secondary" (click)="rows.push({id:'',workflowRole:'READER',executionRole:'READER'})">+ {{'um.addGrant'|t}}</button>}</div><footer><span class="danger-text">{{validation}}</span><button class="primary" [disabled]="busy" (click)="submit()">{{'um.save'|t}}</button></footer></section>}
`})
export class UserManagement implements OnChanges {
 @Input()users:User[]=[];@Input()workflowIds:string[]=[];@Input()namespaces:string[]=[];@Input()busy=false;@Output()save=new EventEmitter<{request:UserRequest;editing:boolean}>();@Output()close=new EventEmitter<void>();
 form:UserRequest|null=null;editing=false;rows:Row[]=[];all=false;validation='';executionRoles:Role[]=['NONE','READER','RUN'];
 create(){this.editing=false;this.all=false;this.form={username:'',displayName:'',password:'',role:'READER',enabled:true,grants:{}};this.rows=[];this.validation='';}
 edit(user:User){this.editing=true;this.form={...user,password:'',grants:{...user.grants}};this.rows=Object.entries(user.grants).map(([id,grant])=>({id,...grant}));this.all=this.rows.some(r=>r.id==='*');this.validation='';}
 allNamespaces(){return this.all;}
 /** Namespaces offered, plus those of existing grants on a deleted namespace. */
 knownNamespaces(){return [...new Set([...this.namespaces,...this.rows.filter(r=>r.id.endsWith('.*')).map(r=>r.id.slice(0,-2))])];}
 hasNamespace(ns:string){return this.rows.some(r=>r.id===ns+'.*');}
 /** Scopes offered as a tree: all namespaces, then each namespace followed by its workflows (indented). */
 scopeTree(){
  const byNs=new Map<string,string[]>();for(const ns of this.knownNamespaces())byNs.set(ns,[]);
  for(const id of this.workflowIds){const ns=id.includes('.')?id.slice(0,id.indexOf('.')):'default';if(!byNs.has(ns))byNs.set(ns,[]);byNs.get(ns)!.push(id);}
  const pad='\u00a0\u00a0\u00a0\u00a0',nodes=[{value:'*',label:tr('um.tree.all'),depth:0}];
  for(const [ns,ids] of [...byNs.entries()].sort(([a],[b])=>a.localeCompare(b))){nodes.push({value:ns+'.*',label:tr('um.tree.ns',{ns}),depth:1});for(const id of [...ids].sort())nodes.push({value:id,label:pad+(id.includes('.')?id.slice(id.indexOf('.')+1):id),depth:2});}
  return nodes;
 }
 usedScope(id:string){return this.rows.some(r=>r.id===id);}
 /** Picking "all namespaces" in the table is the same as choosing it above. */
 scopeChanged(row:Row){if(row.id==='*')this.all=true;this.align(row);}
 /** Administrator covers a whole namespace: it is not offered on a single workflow. */
 workflowRoles(row:Row):Role[]{return row.id==='*'||row.id.endsWith('.*')?['NONE','READER','WRITER','ADMIN']:['NONE','READER','WRITER'];}
 /** Writers and administrators also run their workflows. */
 runs(row:Row){return row.workflowRole==='WRITER'||row.workflowRole==='ADMIN';}
 align(row:Row){if(!this.workflowRoles(row).includes(row.workflowRole))row.workflowRole='WRITER';if(this.runs(row))row.executionRole='RUN';}
 private row(id:string):Row{return {id,workflowRole:'READER',executionRole:'READER'};}
 /** "All" adds the * grant; choosing namespaces removes it, otherwise it would still open every other namespace. */
 setAll(all:boolean){this.all=all;this.rows=this.rows.filter(r=>r.id!=='*');if(all)this.rows.unshift(this.row('*'));}
 toggleNamespace(ns:string,on:boolean){this.rows=this.rows.filter(r=>r.id!==ns+'.*');if(on)this.rows.push(this.row(ns+'.*'));}
 selectAll(on:boolean){for(const ns of this.knownNamespaces())if(on!==this.hasNamespace(ns))this.toggleNamespace(ns,on);}
 removeRow(row:{id:string}){this.rows=this.rows.filter(r=>r!==row);if(row.id==='*')this.all=false;}
 scopeText(user:User){
  if(user.role==='SUPER_ADMIN'||user.grants['*'])return tr('um.nsAll');
  const keys=Object.keys(user.grants),spaces=keys.filter(k=>k.endsWith('.*')).map(k=>k.slice(0,-2)),flows=keys.length-spaces.length;
  return [...spaces,...(flows?[tr('um.flowCount',{count:flows})]:[])].join(', ')||tr('um.noAccess');
 }
 setSuperAdmin(on:boolean){if(this.form)this.form.role=on?'SUPER_ADMIN':'READER';}
 ngOnChanges(){if(this.form&&!this.editing&&this.users.some(u=>u.username===this.form?.username))this.editing=true;}
 submit(){if(!this.form)return;this.rows=this.rows.filter(r=>r.id);if(this.form.role!=='SUPER_ADMIN'&&!this.rows.length){this.validation=tr('um.nsRequired');return;}this.validation='';if(new Set(this.rows.map(r=>r.id)).size!==this.rows.length){this.validation=tr('um.duplicateScope');return;}this.form.grants=Object.fromEntries(this.rows.map(({id,workflowRole,executionRole})=>[id,{workflowRole,executionRole}]));this.save.emit({request:{...this.form},editing:this.editing});this.form.password='';}
}

