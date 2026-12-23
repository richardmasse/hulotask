import {AfterViewInit,Component,ElementRef,EventEmitter,Input,OnChanges,OnDestroy,Output,ViewChild} from '@angular/core';
import {EditorView,basicSetup} from 'codemirror';
import {EditorState,Compartment} from '@codemirror/state';
import {yaml} from '@codemirror/lang-yaml';
import {autocompletion,CompletionContext,Completion,snippetCompletion,acceptCompletion} from '@codemirror/autocomplete';
import {keymap} from '@codemirror/view';
import {indentWithTab} from '@codemirror/commands';
import {linter,Diagnostic} from '@codemirror/lint';
import {oneDark} from '@codemirror/theme-one-dark';
import {parseDocument} from 'yaml';
import {idOf} from './model';

const FLOW_FIELDS=['name','id','namespace','description','inputs','cron','scheduleIds','concurrency','workerGroup','eventWindowStart','eventWindowEnd','tasks'];
const TASK_FIELDS=['name','id','type','description','dependsOn','startWhen','command','url','method','headers','body','workflow','job','params','workerGroup','condition','retries','retryDelaySeconds','timeoutSeconds','continueOnFailure','forEach'];
@Component({selector:'hulotask-yaml-editor',standalone:true,template:'<div #host class="code-host"></div><div class="editor-hint">YAML highlighting · Ctrl+Space for suggestions · Tab to accept · Esc to dismiss</div>'})
export class YamlEditor implements AfterViewInit,OnChanges,OnDestroy {
  @Input() value=''; @Input() readOnly=false; @Input() jobNames:string[]=[]; @Input() pluginTypes:string[]=[];
  @Output() valueChange=new EventEmitter<string>();
  @ViewChild('host',{static:true}) host!:ElementRef<HTMLElement>;
  private editor?:EditorView; private readonly editability=new Compartment(); private updating=false;
  ngAfterViewInit(){this.editor=new EditorView({parent:this.host.nativeElement,state:EditorState.create({doc:this.value,extensions:[keymap.of([{key:'Tab',run:acceptCompletion},indentWithTab]),basicSetup,yaml(),oneDark,this.editability.of(EditorState.readOnly.of(this.readOnly)),EditorView.contentAttributes.of({'aria-label':'Workflow YAML'}),EditorView.lineWrapping,autocompletion({override:[context=>this.complete(context)]}),linter(view=>this.diagnostics(view.state.doc.toString())),EditorView.updateListener.of(update=>{if(update.docChanged&&!this.updating)this.valueChange.emit(update.state.doc.toString());}),EditorView.theme({'&':{height:'530px'},'.cm-scroller':{overflow:'auto',fontFamily:'Consolas, monospace',fontSize:'12px'},'.cm-content':{padding:'18px 0'}})]})});}
  ngOnChanges(){if(!this.editor)return;this.updating=true;try{if(this.editor.state.doc.toString()!==this.value)this.editor.dispatch({changes:{from:0,to:this.editor.state.doc.length,insert:this.value}});this.editor.dispatch({effects:this.editability.reconfigure(EditorState.readOnly.of(this.readOnly))});}finally{this.updating=false;}}
  ngOnDestroy(){this.editor?.destroy();}
  private complete(context:CompletionContext){
    const word=context.matchBefore(/[\w$.-]*/);if(!word||(!context.explicit&&word.from===word.to))return null;
    const line=context.state.doc.lineAt(context.pos);const prefix=line.text.slice(0,context.pos-line.from);
    let options:Completion[]=[];
    if(/job:\s*[\w.-]*$/.test(prefix))options=this.jobNames.map(label=>({label,type:'function',info:'Job published by a connected application'}));
    else if(/dependsOn:/.test(prefix)){try{const flow=parseDocument(context.state.doc.toString()).toJS();options=(flow?.tasks||[]).map((t:{id?:string;name?:string})=>({label:idOf(t),detail:t.name,type:'variable',info:'Workflow node dependency'}));}catch{}}
    else if(/type:\s*[\w-]*$/.test(prefix))options=['shell','http','subflow','job',...this.pluginTypes].map(label=>({label,type:'type'}));
    else if(/startWhen:\s*\w*$/.test(prefix))options=[{label:'all',type:'constant',info:'Every link is satisfied (default)'},{label:'any',type:'constant',info:'As soon as one link is satisfied'}];
    else if(/continueOnFailure:\s*\w*$/.test(prefix))options=['true','false'].map(label=>({label,type:'constant'}));
    else if(/method:\s*\w*$/.test(prefix))options=['GET','POST','PUT','PATCH','DELETE','HEAD'].map(label=>({label,type:'constant'}));
    else if(/command:/.test(prefix))options=[{label:'echo',apply:'echo Hello',info:'Print text to stdout'},{label:'curl',apply:'curl --fail --silent --show-error https://example.com',info:'Call an HTTP endpoint (requires curl)'},{label:'python',apply:'python script.py',info:'Run a Python script (requires Python)'},{label:'node',apply:'node script.js',info:'Run JavaScript (requires Node.js)'},{label:'java',apply:'java -jar application.jar',info:'Run a Java application'},{label:'sleep',apply:'sleep 5',info:'Pause for five seconds (Unix)'},{label:'$HULOTASK_INPUT_NAME',info:'Read the name runtime input (Unix; Windows uses %HULOTASK_INPUT_NAME%)'}].map(o=>({...o,type:'function'}));
    else {const fields=/^\s+/.test(prefix)?TASK_FIELDS:FLOW_FIELDS;options=fields.map(label=>({label,apply:label+': ',type:'property'}));options.push(snippetCompletion('  - name: ${name}\n    type: ${shell}\n    dependsOn: []',{label:'task',type:'text',info:'Add a task'}));}
    return {from:word.from,options,validFor:/[\w$.-]*/};
  }
  private diagnostics(source:string):Diagnostic[]{
    const doc=parseDocument(source,{uniqueKeys:true});const diagnostics:Diagnostic[]=doc.errors.map(error=>({from:Math.min(error.pos?.[0]||0,source.length),to:Math.min(error.pos?.[1]||1,source.length),severity:'error',message:error.message}));
    if(diagnostics.length)return diagnostics;
    try{const value=doc.toJS();if(value&&typeof value==='object'&&!Array.isArray(value)){for(const key of Object.keys(value)){if(!FLOW_FIELDS.includes(key)){const offset=Math.max(0,source.indexOf(key+':'));diagnostics.push({from:offset,to:offset+key.length,severity:'error',message:'Unknown workflow field: '+key});}}}}catch{}
    return diagnostics;
  }
}

